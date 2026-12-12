package io.github.xiaowuiot.protocol.hj212;

import io.github.xiaowuiot.protocol.codec.stats.CodecStats;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
         * 一组收齐了，parts 按 PNO 排好。
         * <p>
         * 逐包交出（{@link SplitMode#PASS_THROUGH}）时，组包器只有在监听器覆盖了这个方法时才把各包留在内存里；
         * 只关心"收齐没有"的话覆盖 {@link #onCompleted(String, int)}，内存只占包号
         */
        default void onComplete(String key, List<Hj212Packet> parts) {
        }

        /**
         * 一组收齐了（两种交出方式都回调），只给组键和总包数，不需要组包器保留各包
         */
        default void onCompleted(String key, int pnum) {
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
     * 每台设备、每次交互一个缓冲，超过 timeoutMillis 没收齐的丢弃并回调 {@link GroupListener#onTimeout}。
     * <p>
     * 内存上限：
     * <ul>
     *     <li>逐包交出时默认只记收到了哪些包号，不留报文（监听器覆盖了 {@link GroupListener#onComplete(String, List)} 时才留）</li>
     *     <li>留在内存里的报文合计不超过 {@link #setMaxBytes 字节上限}（默认 {@value #DEFAULT_MAX_BYTES} 字节），
     *     超了把最老的组按超时处理，计数 {@code hj212.split.evicted}</li>
     *     <li>每台设备最多 8 组、全部设备最多 1 万组，超了同样挤掉最老的</li>
     * </ul>
     * 组按创建先后排队，清理超时只看队头，不遍历全部组。
     */
    public static final class Assembler {
        /** 总包数上限：历史数据一次也就几十包，离谱的 PNUM 直接当坏数据 */
        private static final int MAX_PNUM = 512;
        /** 一台设备同时在拼的组数、所有设备加起来的组数：每换一个 DataTime 就是一个新组，不限的话能被刷爆 */
        private static final int MAX_GROUPS_PER_MN = 8;
        private static final int MAX_GROUPS = 10000;
        /** 留在内存里的报文合计上限，默认 64 MB */
        public static final long DEFAULT_MAX_BYTES = 64L * 1024 * 1024;
        /** 挤掉、清理未收齐的组时计数用的键（{@link io.github.xiaowuiot.protocol.codec.stats.CodecStats}） */
        public static final String EVICTED_COUNTER = "hj212.split.evicted";

        private final long timeoutMillis;
        private final SplitMode mode;
        /** 按创建先后排列（LinkedHashMap 的插入顺序），队头最老 */
        private final Map<String, Group> groups = new LinkedHashMap<>();
        /** 每台设备的组键，按创建先后 */
        private final Map<String, ArrayDeque<String>> keysByMn = new HashMap<>();
        private volatile GroupListener listener;
        private volatile boolean retainParts;
        private LongSupplier clock = System::currentTimeMillis;
        private long maxBytes = DEFAULT_MAX_BYTES;
        private long bytes;
        private long evicted;

        private static final class Group {
            final long createdAt;
            final String mn;
            final int pnum;
            final BitSet received;
            /** 只在需要交出各包（合并、监听器要各包）时才留报文，否则为 null */
            final TreeMap<Integer, Hj212Packet> parts;
            long bytes;

            Group(long createdAt, String mn, int pnum, boolean retain) {
                this.createdAt = createdAt;
                this.mn = mn;
                this.pnum = pnum;
                this.received = new BitSet(pnum + 1);
                this.parts = retain ? new TreeMap<>() : null;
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
            this.retainParts = mode == SplitMode.MERGE;
        }

        public SplitMode mode() {
            return mode;
        }

        public void setListener(GroupListener listener) {
            this.listener = listener;
            this.retainParts = mode == SplitMode.MERGE || wantsParts(listener);
        }

        /**
         * 留在内存里的报文合计上限（字节，按报文内容估算），超了把最老的组按超时处理。默认 {@value #DEFAULT_MAX_BYTES}
         */
        public synchronized void setMaxBytes(long maxBytes) {
            this.maxBytes = Math.max(1, maxBytes);
        }

        /**
         * 现在留在内存里的报文估算字节数
         */
        public synchronized long bytes() {
            return bytes;
        }

        /**
         * 因为缓冲满、超时以外的原因被挤掉的组数（累计）
         */
        public synchronized long evicted() {
            return evicted;
        }

        void setClock(LongSupplier clock) {
            this.clock = clock;
        }

        /**
         * 监听器有没有覆盖要各包的回调：没覆盖的话逐包交出时不用留报文
         */
        private static boolean wantsParts(GroupListener l) {
            if (l == null) {
                return false;
            }
            try {
                return l.getClass().getMethod("onComplete", String.class, List.class).getDeclaringClass()
                        != GroupListener.class;
            } catch (NoSuchMethodException e) {
                return true;
            }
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
                g = new Group(clock.getAsLong(), p.getMn(), pnum, merge || retainParts);
                groups.put(key, g);
                keysByMn.computeIfAbsent(p.getMn(), k -> new ArrayDeque<>()).addLast(key);
            }
            // 现场机没收到 9014 会重发同一包：同一个 PNO 只算一次
            g.received.set(pno);
            if (g.parts != null) {
                Hj212Packet old = g.parts.put(pno, p);
                long size = sizeOf(p) - (old == null ? 0 : sizeOf(old));
                g.bytes += size;
                bytes += size;
                if (bytes > maxBytes) {
                    evictForBytes(key);
                }
            }
            if (g.received.cardinality() < pnum) {
                return merge ? Collections.<Hj212Packet>emptyList() : Collections.singletonList(p);
            }
            remove(key, g);
            GroupListener l = listener;
            List<Hj212Packet> parts = g.parts == null ? null : new ArrayList<>(g.parts.values());
            if (l != null) {
                if (parts != null) {
                    l.onComplete(key, parts);
                }
                l.onCompleted(key, pnum);
            }
            if (!merge) {
                return Collections.singletonList(p);
            }
            if (parts == null) {
                // 建组时没留报文（逐包交出时中途换了交出方式），没法合并
                return Collections.emptyList();
            }
            return Collections.singletonList(merge(parts, key));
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
         * 清理超时没收齐的组，回调 {@link GroupListener#onTimeout}。每次 offer 时会顺带调用，也可以定时调用。
         * 组按创建先后排队，从队头看起，遇到没超时的就停
         */
        public synchronized void sweep() {
            long now = clock.getAsLong();
            Iterator<Map.Entry<String, Group>> it = groups.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Group> e = it.next();
                if (now - e.getValue().createdAt <= timeoutMillis) {
                    break;
                }
                it.remove();
                forget(e.getKey(), e.getValue());
                timeout(e.getKey(), e.getValue());
            }
        }

        private void remove(String key, Group g) {
            groups.remove(key);
            forget(key, g);
        }

        /**
         * 组已经从 groups 里拿掉之后：设备索引和字节数跟着减
         */
        private void forget(String key, Group g) {
            bytes -= g.bytes;
            ArrayDeque<String> keys = keysByMn.get(g.mn);
            if (keys != null) {
                keys.remove(key);
                if (keys.isEmpty()) {
                    keysByMn.remove(g.mn);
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
                if (!g.received.get(i)) {
                    missing.add(i);
                }
            }
            l.onTimeout(key, g.pnum, missing);
        }

        private void evict(String key) {
            Group g = groups.remove(key);
            if (g == null) {
                return;
            }
            forget(key, g);
            evicted++;
            CodecStats.increment(EVICTED_COUNTER);
            timeout(key, g);
        }

        private void evictIfFull(String mn) {
            ArrayDeque<String> keys = keysByMn.get(mn);
            if (keys != null && keys.size() >= MAX_GROUPS_PER_MN) {
                evict(keys.peekFirst());
            }
            if (groups.size() >= MAX_GROUPS) {
                evict(groups.keySet().iterator().next());
            }
        }

        /**
         * 报文合计超过字节上限：从最老的组挤起，正在收的这组留着
         */
        private void evictForBytes(String current) {
            Iterator<String> it = groups.keySet().iterator();
            while (bytes > maxBytes && it.hasNext()) {
                String oldest = it.next();
                if (oldest.equals(current)) {
                    continue;
                }
                Group g = groups.get(oldest);
                it.remove();
                forget(oldest, g);
                evicted++;
                CodecStats.increment(EVICTED_COUNTER);
                timeout(oldest, g);
                it = groups.keySet().iterator();
            }
        }

        /**
         * 一包报文大概占多少内存：按参数和因子字段的字符数估（Java 字符串每字符 1~2 字节，另加对象开销）
         */
        static long sizeOf(Hj212Packet p) {
            long n = 256;
            for (Map.Entry<String, String> e : p.getParams().entrySet()) {
                n += 48 + len(e.getKey()) + len(e.getValue());
            }
            for (Map.Entry<String, Map<String, String>> f : p.getFactors().entrySet()) {
                n += 64 + len(f.getKey());
                for (Map.Entry<String, String> e : f.getValue().entrySet()) {
                    n += 48 + len(e.getKey()) + len(e.getValue());
                }
            }
            return n;
        }

        private static int len(String s) {
            return s == null ? 0 : s.length() * 2;
        }
    }
}
