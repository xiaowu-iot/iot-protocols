package io.github.xiaowuiot.protocol.hj212;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * HJ212 数据段。
 * <pre>
 * QN=20160801085857223;ST=32;CN=2011;PW=123456;MN=010000A8900016F000169DC0;Flag=5;CP=&amp;&amp;DataTime=20160801085857;w01018-Rtd=101.5,w01018-Flag=N&amp;&amp;
 * </pre>
 * <ul>
 *     <li>QN 请求编码，yyyyMMddHHmmssSSS，应答时原样带回，用它匹配请求和应答</li>
 *     <li>ST 系统编码：21 地表水、22 空气、31 大气环境污染源、32 地表水体环境污染源、91 系统交互</li>
 *     <li>CN 命令编码：2011 实时数据、2051 分钟数据、2061 小时数据、2031 日数据、9014 数据应答……</li>
 *     <li>MN 2017 版叫监测点编码（设备唯一标识），2025 版叫数采仪入网编码，由上位机按硬件指纹分配（1001 / 1002）</li>
 *     <li>Flag：bit0 是否需要应答，bit1 是否分包，bit2~7 协议版本（2005 版为 0，2017 版为 1，2025 版为 2）</li>
 *     <li>RF 补传标志（2025 版新增）：RF=1 表示这是补传的历史数据，放在 PNO 后面、CP 前面，不是补传就没有这个字段</li>
 *     <li>CP 指令参数，{@code &&} 包起来，组之间用分号、组内用逗号分隔</li>
 * </ul>
 */
public class Hj212Packet {

    public static final String CN_REALTIME = "2011";
    public static final String CN_MINUTE = "2051";
    public static final String CN_HOUR = "2061";
    public static final String CN_DAY = "2031";
    public static final String CN_REQUEST_ACK = "9011";
    public static final String CN_EXEC_RESULT = "9012";
    public static final String CN_NOTIFY_ACK = "9013";
    public static final String CN_DATA_ACK = "9014";

    public static final String ST_SYSTEM = "91";

    /**
     * 版本号写在 Flag 的 bit2~7：2005 版是 0，2017 版是 1，2025 版是 2
     */
    public static final int VERSION_2005 = 0;
    public static final int VERSION_2017 = 1;
    public static final int VERSION_2025 = 2;
    public static final int FLAG_NEED_ACK = 1;
    public static final int FLAG_SPLIT = 1 << 1;

    private String qn;
    private String st;
    private String cn;
    private String pw;
    private String mn;
    private int flag;
    private Integer pnum;
    private Integer pno;
    /**
     * 补传标志 RF（2025 版）：true 表示 RF=1，补传的历史数据
     */
    private boolean refill;
    /**
     * 收到的报文是加密的（2025 版）。不在报文里，接收时由解码器标记
     */
    private boolean encrypted;
    /**
     * 发送时用这个密钥加密 CP（2025 版，见 {@link Hj212Crypto}）。null 表示明文发送
     */
    private byte[] cipherKey;
    /**
     * 是不是对平台某个请求的回复数据（比如平台提取的历史数据）。不在报文里，接收时由服务端标记
     */
    private boolean requested;

    /**
     * CP 里不属于某个监测因子的字段，比如 DataTime、RtdInterval
     */
    private final Map<String, String> params = new LinkedHashMap<>();

    /**
     * 监测因子：因子编码 → 字段（Rtd、Avg、Min、Max、Cou、Flag……）→ 值。
     * 比如 {@code w01018-Rtd=101.5} 存成 {@code w01018 → {Rtd → 101.5}}
     */
    private final Map<String, Map<String, String>> factors = new LinkedHashMap<>();

    /**
     * 打日志用：新密钥 NewSK 换成星号（6.4.3 f 不应以明文形式显示密钥），其他参数原样。没有 NewSK 时返回原 Map
     */
    public static Map<String, String> maskSecrets(Map<String, String> params) {
        if (params == null || !params.containsKey("NewSK")) {
            return params;
        }
        Map<String, String> masked = new LinkedHashMap<>(params);
        masked.put("NewSK", "****************");
        return masked;
    }

    /**
     * CP 里的全部项，按报文里的原始顺序，重复的也留着
     */
    private final List<Item> items = new ArrayList<>();

    private final List<Hj212Anomaly> anomalies = new ArrayList<>();

    /**
     * 报文里 RF 的原值，没有这个字段为 null
     */
    private String rfRaw;

    /**
     * CP 里的一项。参数（DataTime）的 code 为 null；监测因子（w01018-Rtd）的 code 是 w01018、field 是 Rtd
     */
    public static final class Item {
        private final String code;
        private final String field;
        private final String value;

        public Item(String code, String field, String value) {
            this.code = code;
            this.field = field;
            this.value = value;
        }

        public String code() {
            return code;
        }

        public String field() {
            return field;
        }

        public String value() {
            return value;
        }

        /**
         * 报文里的字段名：参数是 DataTime，监测因子是 w01018-Rtd
         */
        public String key() {
            return code == null ? field : code + "-" + field;
        }

        public boolean isFactor() {
            return code != null;
        }

        @Override
        public String toString() {
            return key() + "=" + value;
        }
    }

    public boolean isRequested() {
        return requested;
    }

    public Hj212Packet markRequested() {
        this.requested = true;
        return this;
    }

    public boolean needAck() {
        return (flag & FLAG_NEED_ACK) != 0;
    }

    public boolean isSplit() {
        return (flag & FLAG_SPLIT) != 0;
    }

    public int version() {
        return flag >> 2;
    }

    /**
     * 生成对这条数据的应答 9014：QN 原样带回
     */
    public Hj212Packet dataAck() {
        Hj212Packet ack = new Hj212Packet();
        ack.qn = qn;
        ack.st = ST_SYSTEM;
        ack.cn = CN_DATA_ACK;
        ack.pw = pw;
        ack.mn = mn;
        // 应答用和对方一样的版本：2005 版的数采仪不认识 2017 版的版本号
        ack.flag = version() << 2;
        return ack;
    }

    /**
     * 生成一条和本包"同一次交互"的回复：QN、MN、PW 原样带回，ST 用系统交互 91。
     * 9011 请求应答、9012 执行结果、9013 通知应答都这样组包；命令返回的数据（比如 1011 的现场机时间）
     * 用原来的 CN 和 ST，见 {@link #dataReply()}
     */
    public Hj212Packet reply(String replyCn) {
        Hj212Packet r = new Hj212Packet();
        r.qn = qn;
        r.st = ST_SYSTEM;
        r.cn = replyCn;
        r.pw = pw;
        r.mn = mn;
        r.flag = version() << 2;
        return r;
    }

    /**
     * 命令返回的数据包：QN、ST、CN 都和请求一样
     */
    public Hj212Packet dataReply() {
        Hj212Packet r = reply(cn);
        r.st = st;
        return r;
    }

    public Hj212Packet removeParam(String key) {
        params.remove(key);
        items.removeIf(i -> i.code == null && i.field.equals(key));
        return this;
    }

    public String getParam(String key) {
        return params.get(key);
    }

    /**
     * 设置参数。已有同名参数时改值，位置不变
     */
    public Hj212Packet putParam(String key, String value) {
        params.put(key, value);
        setItem(null, key, value);
        return this;
    }

    /**
     * 设置监测因子的字段。已有同名字段时改值，位置不变
     */
    public Hj212Packet putFactor(String code, String field, String value) {
        factors.computeIfAbsent(code, k -> new LinkedHashMap<>()).put(field, value);
        setItem(code, field, value);
        return this;
    }

    /**
     * 解析时用：照原样追加一项，同名的也追加（参数表、因子表里后一个覆盖前一个）
     */
    void addParsedItem(String code, String field, String value) {
        if (code == null) {
            params.put(field, value);
        } else {
            factors.computeIfAbsent(code, k -> new LinkedHashMap<>()).put(field, value);
        }
        items.add(new Item(code, field, value));
    }

    private void setItem(String code, String field, String value) {
        for (int i = items.size() - 1; i >= 0; i--) {
            Item it = items.get(i);
            if (java.util.Objects.equals(it.code, code) && it.field.equals(field)) {
                items.set(i, new Item(code, field, value));
                return;
            }
        }
        items.add(new Item(code, field, value));
    }

    /**
     * CP 里的全部项，按报文原始顺序，同名重复的也都在（{@link #getParams()}、{@link #getFactors()} 只留最后一个）
     */
    public List<Item> getItems() {
        return Collections.unmodifiableList(items);
    }

    /**
     * 解析、解码、归属时记下的不合规之处，见 {@link Hj212Anomaly}
     */
    public List<Hj212Anomaly> getAnomalies() {
        return Collections.unmodifiableList(anomalies);
    }

    public boolean hasAnomaly(Hj212Anomaly.Type type) {
        for (Hj212Anomaly a : anomalies) {
            if (a.type() == type) {
                return true;
            }
        }
        return false;
    }

    public Hj212Packet addAnomaly(Hj212Anomaly anomaly) {
        anomalies.add(anomaly);
        return this;
    }

    /**
     * 分包归属：同一组的分包 key 相同（MN/CN/PNUM/DataTime，见 {@link Hj212Split#groupKey}）。
     * 逐包交出时下游可以拿来去重、发现缺包；合并后的包 pno 为 null
     */
    public static final class SplitGroup {
        private final String key;
        private final Integer pno;
        private final int pnum;

        public SplitGroup(String key, Integer pno, int pnum) {
            this.key = key;
            this.pno = pno;
            this.pnum = pnum;
        }

        public String key() {
            return key;
        }

        public Integer pno() {
            return pno;
        }

        public int pnum() {
            return pnum;
        }

        @Override
        public String toString() {
            return key + " " + (pno == null ? "合并" : pno + "/" + pnum);
        }
    }

    private SplitGroup splitGroup;

    /**
     * 经过组包器的分包才有，见 {@link SplitGroup}
     */
    public SplitGroup getSplitGroup() {
        return splitGroup;
    }

    void setSplitGroup(SplitGroup splitGroup) {
        this.splitGroup = splitGroup;
    }

    /**
     * 报文里 RF 字段的原值（RF=0、RF=2 这类也照样留着），没有 RF 字段为 null
     */
    public String getRfRaw() {
        return rfRaw;
    }

    void setRfRaw(String rfRaw) {
        this.rfRaw = rfRaw;
    }

    public Map<String, String> getParams() {
        return Collections.unmodifiableMap(params);
    }

    public Map<String, Map<String, String>> getFactors() {
        return Collections.unmodifiableMap(factors);
    }

    public String getQn() {
        return qn;
    }

    public Hj212Packet setQn(String qn) {
        this.qn = qn;
        return this;
    }

    public String getSt() {
        return st;
    }

    public Hj212Packet setSt(String st) {
        this.st = st;
        return this;
    }

    public String getCn() {
        return cn;
    }

    public Hj212Packet setCn(String cn) {
        this.cn = cn;
        return this;
    }

    public String getPw() {
        return pw;
    }

    public Hj212Packet setPw(String pw) {
        this.pw = pw;
        return this;
    }

    public String getMn() {
        return mn;
    }

    public Hj212Packet setMn(String mn) {
        this.mn = mn;
        return this;
    }

    public int getFlag() {
        return flag;
    }

    public Hj212Packet setFlag(int flag) {
        this.flag = flag;
        return this;
    }

    public Integer getPnum() {
        return pnum;
    }

    public Hj212Packet setPnum(Integer pnum) {
        this.pnum = pnum;
        return this;
    }

    public Integer getPno() {
        return pno;
    }

    public Hj212Packet setPno(Integer pno) {
        this.pno = pno;
        return this;
    }

    public boolean isRefill() {
        return refill;
    }

    public Hj212Packet setRefill(boolean refill) {
        this.refill = refill;
        this.rfRaw = refill ? "1" : null;
        return this;
    }

    public boolean isEncrypted() {
        return encrypted;
    }

    public Hj212Packet markEncrypted() {
        this.encrypted = true;
        return this;
    }

    /**
     * 收到的加密报文：记下是用哪把密钥解开的，平台回给这台设备的加密命令用同一把
     */
    public Hj212Packet markEncrypted(byte[] key) {
        this.encrypted = true;
        this.cipherKey = key;
        return this;
    }

    public byte[] getCipherKey() {
        return cipherKey;
    }

    /**
     * 发送时加密 CP。key 为 null 表示明文
     */
    public Hj212Packet encryptWith(byte[] key) {
        this.cipherKey = key;
        return this;
    }

    @Override
    public String toString() {
        return "Hj212Packet{CN=" + cn + ", MN=" + mn + ", QN=" + qn + ", Flag=" + flag + (refill ? ", RF=1" : "")
                + ", params=" + maskSecrets(params)
                + ", factors=" + factors + '}';
    }
}
