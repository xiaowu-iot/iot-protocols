package io.github.xiaowuiot.protocol.hj212;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * 分包和组包。
 * <p>
 * 两版标准都规定数据段 0~1024 字节（表 2）、CP 0~950 字节（表 3），因子多的时候（比如 VOCs 监测几十个因子，
 * 或者 3020 提取一大串现场机信息）一包装不下，要拆成多包：每包都有完整的包头，Flag 的 bit1 置 1，
 * 带上 PNUM（总包数）和 PNO（包号，从 1 开始）。
 * <p>
 * 拆的时候按 CP 的"组"拆（一个因子的所有字段是一组），不能把一组拆到两包里；
 * DataTime 这类公共参数每包都带，这样每一包单独拿出来也是完整、可解析的数据。
 * <p>
 * 两版附录 C 的拆分包示例（2017 C.49、C.50，2025 C.57、C.58）里每一包的 QN 都不同（…534、…535），
 * 所以组包不能按 QN 归组，要按 MN + CN + PNUM + DataTime。
 */
public final class Hj212Split {

    public static final int MAX_DATA_LENGTH = Hj212Format.STANDARD_MAX_DATA_LENGTH;

    private Hj212Split() {
    }

    /**
     * 收到分包后怎么交出去
     */
    public enum SplitMode {
        /**
         * 每包立即交出（{@code Hj212Server} 的默认）：原文示例每包都带 DataTime，单包本身就能入库，下游按
         * (MN, CN, DataTime, 因子, 字段) 幂等写入；包上带 {@link Hj212Packet#getSplitGroup()}，可以拿来去重、补包
         */
        PASS_THROUGH,
        /**
         * 收齐再合并成一包交出（0.1 版的做法）
         */
        MERGE
    }

    /**
     * 发送侧分包的参数
     */
    public static final class SplitOptions {
        private int maxDataLength = Hj212Format.STANDARD_MAX_DATA_LENGTH;
        private int maxCpLength = Hj212Format.STANDARD_MAX_CP_LENGTH;
        private Supplier<String> qnSupplier;
        private boolean firstPartKeepsQn;

        /**
         * 按标准上限（1024 / 950），共用原 QN。转发时一般要配上 {@link #qnSupplier(Supplier)}
         */
        public static SplitOptions standard() {
            return new SplitOptions();
        }

        public SplitOptions maxDataLength(int maxDataLength) {
            this.maxDataLength = maxDataLength;
            return this;
        }

        public SplitOptions maxCpLength(int maxCpLength) {
            this.maxCpLength = maxCpLength;
            return this;
        }

        /**
         * 每包一个新 QN（原文示例每包 QN 都不同）；null 表示各包共用原 QN
         */
        public SplitOptions qnSupplier(Supplier<String> qnSupplier) {
            this.qnSupplier = qnSupplier;
            return this;
        }

        /**
         * 第一包沿用原 QN，后面的包用新 QN
         */
        public SplitOptions firstPartKeepsQn(boolean on) {
            this.firstPartKeepsQn = on;
            return this;
        }
    }

    /**
     * 拆包（0.1 版的做法）：只看数据段长度，各包共用原 QN；PNUM / PNO 按 4 位估长。不超过上限时原样返回
     *
     * @deprecated 原文示例每包新 QN，且 CP 另有 950 字节上限，用 {@link #split(Hj212Packet, SplitOptions)}
     */
    @Deprecated
    public static List<Hj212Packet> split(Hj212Packet p, int maxDataLength) {
        List<Hj212Packet> result = new ArrayList<>();
        if (length(Hj212Format.format(p)) <= maxDataLength) {
            result.add(p);
            return result;
        }
        Iterator<Map.Entry<String, Map<String, String>>> factors = p.getFactors().entrySet().iterator();
        Hj212Packet current = null;
        while (factors.hasNext()) {
            Map.Entry<String, Map<String, String>> f = factors.next();
            if (current == null) {
                current = emptyPart(p);
            }
            Hj212Packet trial = copy(current);
            f.getValue().forEach((k, v) -> trial.putFactor(f.getKey(), k, v));
            // 按最长的 PNUM / PNO（各 4 位）估算长度，填上真实值之后只会更短
            trial.setPnum(9999).setPno(9999);
            if (length(Hj212Format.format(trial)) > maxDataLength && !current.getFactors().isEmpty()) {
                result.add(current);
                current = emptyPart(p);
                Hj212Packet c = current;
                f.getValue().forEach((k, v) -> c.putFactor(f.getKey(), k, v));
            } else {
                trial.setPnum(null).setPno(null);
                current = trial;
            }
        }
        if (current != null) {
            result.add(current);
        }
        for (int i = 0; i < result.size(); i++) {
            result.get(i).setPnum(result.size()).setPno(i + 1);
        }
        return result;
    }

    /**
     * 拆包：每包数据段不超过 maxDataLength、CP 不超过 maxCpLength（都按 UTF-8 字节），一个因子的字段不拆开，
     * 公共参数每包都带，补传（RF=1）每包都带。PNUM / PNO 按实际位数估长。不超过上限时原样返回（一包，不置分包标志）
     *
     * @throws IllegalArgumentException 单个因子组（或者公共参数）本身就超过上限，没法拆
     */
    public static List<Hj212Packet> split(Hj212Packet p, SplitOptions o) {
        String qnPlaceholder = placeholderQn(p.getQn());
        if (fits(withQn(p, qnPlaceholder), o, 0)) {
            return Collections.singletonList(p);
        }
        int digits = 1;
        List<Hj212Packet> parts;
        while (true) {
            parts = pack(p, o, digits, qnPlaceholder);
            int need = String.valueOf(parts.size()).length();
            if (need <= digits) {
                break;
            }
            digits = need;
        }
        for (int i = 0; i < parts.size(); i++) {
            Hj212Packet part = parts.get(i);
            part.setPnum(parts.size()).setPno(i + 1);
            String qn = p.getQn();
            if (o.qnSupplier != null && !(i == 0 && o.firstPartKeepsQn)) {
                qn = o.qnSupplier.get();
            }
            part.setQn(qn);
            if (!fits(part, o, -1)) {
                throw new IllegalArgumentException("第 " + (i + 1) + " 包加上 QN 后超过上限，QN 太长：" + qn);
            }
        }
        return parts;
    }

    private static List<Hj212Packet> pack(Hj212Packet p, SplitOptions o, int digits, String qn) {
        List<Hj212Packet> result = new ArrayList<>();
        Hj212Packet current = emptyPart(p).setQn(qn);
        if (!fits(current, o, digits)) {
            throw new IllegalArgumentException("公共参数本身就超过上限，没法分包");
        }
        for (Map.Entry<String, Map<String, String>> f : p.getFactors().entrySet()) {
            Hj212Packet trial = copy(current);
            f.getValue().forEach((k, v) -> trial.putFactor(f.getKey(), k, v));
            if (fits(trial, o, digits)) {
                current = trial;
                continue;
            }
            if (current.getFactors().isEmpty()) {
                throw new IllegalArgumentException("因子 " + f.getKey() + " 的字段合起来就超过上限，没法分包");
            }
            result.add(current);
            current = emptyPart(p).setQn(qn);
            Hj212Packet c = current;
            f.getValue().forEach((k, v) -> c.putFactor(f.getKey(), k, v));
            if (!fits(current, o, digits)) {
                throw new IllegalArgumentException("因子 " + f.getKey() + " 的字段合起来就超过上限，没法分包");
            }
        }
        result.add(current);
        return result;
    }

    /**
     * @param digits 按几位的 PNUM / PNO 估长；0 表示不分包，-1 表示包上已经填好了
     */
    private static boolean fits(Hj212Packet p, SplitOptions o, int digits) {
        Hj212Packet m = p;
        if (digits > 0) {
            int max = (int) Math.pow(10, digits) - 1;
            m = copy(p).setFlag(p.getFlag()).setPnum(max).setPno(max);
        }
        String data = Hj212Format.format(m);
        int cp = data.indexOf(Hj212Format.CP_START);
        return length(data) <= o.maxDataLength && length(data.substring(cp)) <= o.maxCpLength;
    }

    private static String placeholderQn(String qn) {
        int len = Math.max(qn == null ? 0 : qn.length(), 17);
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append('9');
        }
        return sb.toString();
    }

    private static Hj212Packet withQn(Hj212Packet p, String qn) {
        Hj212Packet c = copy(p).setFlag(p.getFlag()).setQn(qn).setPnum(p.getPnum()).setPno(p.getPno());
        return c;
    }

    private static Hj212Packet emptyPart(Hj212Packet p) {
        Hj212Packet part = new Hj212Packet().setQn(p.getQn()).setSt(p.getSt()).setCn(p.getCn()).setPw(p.getPw())
                .setMn(p.getMn()).setFlag(p.getFlag() | Hj212Packet.FLAG_SPLIT).setRefill(p.isRefill());
        p.getParams().forEach(part::putParam);
        return part;
    }

    private static Hj212Packet copy(Hj212Packet p) {
        Hj212Packet c = emptyPart(p).setFlag(p.getFlag());
        p.getFactors().forEach((code, fields) -> fields.forEach((k, v) -> c.putFactor(code, k, v)));
        return c;
    }

    private static int length(String data) {
        return data.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * 组包进度回调
     */
    public interface GroupListener {
        /**
         * 一组收齐了，parts 按 PNO 排好
         */
        default void onComplete(String key, List<Hj212Packet> parts) {
        }

        /**
         * 超时（或者被挤出缓冲）还没收齐，missingPnos 是缺的包号，可以拿来补采
         */
        default void onTimeout(String key, int pnum, Set<Integer> missingPnos) {
        }
    }

    /**
     * 组包键：MN/CN/PNUM/DataTime。没有 DataTime 时只能退回 MN/CN/PNUM/QN（每包新 QN 的设备就凑不齐了），
     * 并在包上记 {@code SPLIT_WITHOUT_DATATIME}
     */
    public static String groupKey(Hj212Packet p) {
        String dataTime = p.getParam("DataTime");
        String tail = dataTime != null ? dataTime : "QN:" + p.getQn();
        return p.getMn() + "/" + p.getCn() + "/" + p.getPnum() + "/" + tail;
    }

    /**
     * 组包：同一组（{@link #groupKey}）的分包，按 {@link SplitMode} 逐包交出或者收齐合并。
     * 每台设备、每次交互一个缓冲，超过 timeoutMillis 没收齐的丢弃并回调 {@link GroupListener#onTimeout}
     */
    public static final class Assembler {
        /** 总包数上限：历史数据一次也就几十包，离谱的 PNUM 直接当坏数据 */
        private static final int MAX_PNUM = 512;
        /** 一台设备同时在拼的组数、所有设备加起来的组数：每换一个 DataTime 就是一个新组，不限的话能被刷爆 */
        private static final int MAX_GROUPS_PER_MN = 8;
        private static final int MAX_GROUPS = 10000;

        private final long timeoutMillis;
        private final SplitMode mode;
        private final Map<String, Group> groups = new LinkedHashMap<>();
        private volatile GroupListener listener;
        private LongSupplier clock = System::currentTimeMillis;

        private static final class Group {
            final long createdAt;
            final String mn;
            final int pnum;
            final TreeMap<Integer, Hj212Packet> parts = new TreeMap<>();

            Group(long createdAt, String mn, int pnum) {
                this.createdAt = createdAt;
                this.mn = mn;
                this.pnum = pnum;
            }
        }

        /**
         * 收齐合并（{@link SplitMode#MERGE}），和 0.1 版一样；组键改为 MN/CN/PNUM/DataTime
         */
        public Assembler(long timeoutMillis) {
            this(timeoutMillis, SplitMode.MERGE);
        }

        public Assembler(long timeoutMillis, SplitMode mode) {
            this.timeoutMillis = timeoutMillis;
            this.mode = mode;
        }

        public SplitMode mode() {
            return mode;
        }

        public void setListener(GroupListener listener) {
            this.listener = listener;
        }

        void setClock(LongSupplier clock) {
            this.clock = clock;
        }

        /**
         * 0.1 版的接口：收齐了返回合并后的包，还没收齐返回 null；不是分包、或者 2025 版的分包原样返回
         */
        public synchronized Hj212Packet add(Hj212Packet p) {
            if (!isPart(p) || p.version() >= Hj212Packet.VERSION_2025) {
                return p;
            }
            List<Hj212Packet> r = accept(p, true);
            return r.isEmpty() ? null : r.get(0);
        }

        /**
         * 交给组包器，返回现在可以交出去的包：{@link SplitMode#PASS_THROUGH} 每次都是 [p]；
         * {@link SplitMode#MERGE} 收齐返回 [合并后的包]，没收齐返回空表。不是分包的原样返回 [p]
         */
        public synchronized List<Hj212Packet> offer(Hj212Packet p) {
            if (!isPart(p)) {
                return Collections.singletonList(p);
            }
            return accept(p, mode == SplitMode.MERGE);
        }

        private static boolean isPart(Hj212Packet p) {
            return p.isSplit() && p.getPnum() != null && p.getPno() != null;
        }

        private List<Hj212Packet> accept(Hj212Packet p, boolean merge) {
            int pnum = p.getPnum();
            int pno = p.getPno();
            if (pnum < 1 || pnum > MAX_PNUM || pno < 1 || pno > pnum) {
                // 越界的包序号也算进"收齐"的话，缺包时会拼出一个残缺的结果；逐包交出时这一包本身照样交出
                return merge ? Collections.<Hj212Packet>emptyList() : Collections.singletonList(p);
            }
            sweep();
            String key = groupKey(p);
            if (p.getParam("DataTime") == null && !p.hasAnomaly(Hj212Anomaly.Type.SPLIT_WITHOUT_DATATIME)) {
                p.addAnomaly(new Hj212Anomaly(Hj212Anomaly.Type.SPLIT_WITHOUT_DATATIME, -1, key));
            }
            p.setSplitGroup(new Hj212Packet.SplitGroup(key, pno, pnum));
            Group g = groups.get(key);
            if (g == null) {
                evictIfFull(p.getMn());
                g = new Group(clock.getAsLong(), p.getMn(), pnum);
                groups.put(key, g);
            }
            // 现场机没收到 9014 会重发同一包：同一个 PNO 只算一次
            g.parts.put(pno, p);
            if (g.parts.size() < pnum) {
                return merge ? Collections.<Hj212Packet>emptyList() : Collections.singletonList(p);
            }
            groups.remove(key);
            List<Hj212Packet> parts = new ArrayList<>(g.parts.values());
            GroupListener l = listener;
            if (l != null) {
                l.onComplete(key, parts);
            }
            return Collections.singletonList(merge ? merge(parts, key) : p);
        }

        private static Hj212Packet merge(List<Hj212Packet> parts, String key) {
            Hj212Packet first = parts.get(0);
            Hj212Packet merged = new Hj212Packet().setQn(first.getQn()).setSt(first.getSt()).setCn(first.getCn())
                    .setPw(first.getPw()).setMn(first.getMn()).setFlag(first.getFlag() & ~Hj212Packet.FLAG_SPLIT)
                    .setRefill(first.isRefill());
            first.getParams().forEach(merged::putParam);
            for (Hj212Packet part : parts) {
                part.getFactors().forEach((code, fields) -> fields.forEach((k, v) -> merged.putFactor(code, k, v)));
            }
            merged.setSplitGroup(new Hj212Packet.SplitGroup(key, null, parts.size()));
            return merged;
        }

        public synchronized int pending() {
            return groups.size();
        }

        /**
         * 清理超时没收齐的组，回调 {@link GroupListener#onTimeout}。每次 offer 时会顺带调用，也可以定时调用
         */
        public synchronized void sweep() {
            long now = clock.getAsLong();
            Iterator<Map.Entry<String, Group>> it = groups.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Group> e = it.next();
                if (now - e.getValue().createdAt > timeoutMillis) {
                    it.remove();
                    timeout(e.getKey(), e.getValue());
                }
            }
        }

        private void timeout(String key, Group g) {
            GroupListener l = listener;
            if (l == null) {
                return;
            }
            Set<Integer> missing = new TreeSet<>();
            for (int i = 1; i <= g.pnum; i++) {
                if (!g.parts.containsKey(i)) {
                    missing.add(i);
                }
            }
            l.onTimeout(key, g.pnum, missing);
        }

        private void evictIfFull(String mn) {
            int sameMn = 0;
            String oldestOfMn = null;
            for (Map.Entry<String, Group> e : groups.entrySet()) {
                if (Objects.equals(e.getValue().mn, mn)) {
                    if (oldestOfMn == null) {
                        oldestOfMn = e.getKey();
                    }
                    sameMn++;
                }
            }
            if (sameMn >= MAX_GROUPS_PER_MN) {
                timeout(oldestOfMn, groups.remove(oldestOfMn));
            }
            if (groups.size() >= MAX_GROUPS) {
                String oldest = groups.keySet().iterator().next();
                timeout(oldest, groups.remove(oldest));
            }
        }
    }
}
