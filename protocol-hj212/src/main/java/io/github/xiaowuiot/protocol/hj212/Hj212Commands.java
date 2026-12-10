package io.github.xiaowuiot.protocol.hj212;

/**
 * 命令编码（CN）、命令表和交互结果，按 HJ 212—2017 表 9、HJ 212—2025 表 12 两版分列。
 * <pre>
 * 类别   CN     2017 版                       2025 版
 * 初始化 1000   设置超时时间及重发次数          同
 *        1001   （预留）                       上传数采仪硬件序号（现场机发，没激活时 MN 为空）
 *        1002   （预留）                       设置数采仪 MN 编码（上位机按硬件指纹赋码）
 * 参数   1011   提取 / 上传现场机时间            同
 *        1012   设置现场机时间                  同
 *        1013   现场机时间校准请求（通知）        同
 *        1014   —                             现场机获取新密钥 / 上位机下发新密钥（两个方向都加密）
 *        1061   提取 / 上传实时数据间隔          同
 *        1062   设置实时数据间隔                同
 *        1063   提取 / 上传分钟数据间隔          同
 *        1064   设置分钟数据间隔                同
 *        1072   设置现场机访问密码              同
 * 数据   2011   取 / 上传污染物实时数据          同（还用于取、传用电监测数据，ST=44）
 *        2012   停止察看污染物实时数据（通知）    停止上传污染物实时数据（通知）
 *        2013   —                             取 / 上传原始监测数据
 *        2021   取 / 上传设备运行状态数据        同
 *        2022   停止察看设备运行状态（通知）      停止上传设备运行状态（通知）
 *        2031   取 / 上传污染物日历史数据        同
 *        2041   取 / 上传设备运行时间日历史数据   同
 *        2051   取 / 上传污染物分钟数据          同
 *        2052   —                             取 / 上传噪声单次测量数据
 *        2061   取 / 上传污染物小时数据          同
 *        2062   —                             取 / 上传自动标样核查（校准）数据
 *        2081   上传数采仪开机时间              同
 *        2111   —                             上传炉膛温度 5 min 均值
 * 控制   3011   零点校准量程校准                零点 / 量程校准与调整
 *        3012   即时采样                       同
 *        3013   启动清洗 / 反吹                 同
 *        3014   比对采样                       —
 *        3015   超标留样（上位机发）/ 上传超标留样信息   上传留样信息（只有现场机发）
 *        3016   设置采样时间周期                —
 *        3017   提取 / 上传采样时间周期          —
 *        3018   提取 / 上传出样时间              提取 / 上传出样时长
 *        3019   提取 / 上传设备唯一标识          同
 *        3020   提取 / 上传现场机信息            同
 *        3021   设置现场机参数                  同
 *        3022   —                             下发即时留样任务
 *        3024   —                             启动标样核查
 * 交互   9011   请求应答                       同
 *        9012   执行结果                       同
 *        9013   通知应答                       同
 *        9014   数据应答                       同
 *        9015   —                             心跳包（现场机发，上位机回 9013）
 * </pre>
 * 方向、命令类型和回包方式见 {@link #spec(String, int)}，平台该回什么应答见 {@link #ackFor(Hj212Packet)}。
 * 每条命令 CP 里带哪些字段，以标准原文为准。
 */
public final class Hj212Commands {

    public static final String SET_TIMEOUT = "1000";
    public static final String HARDWARE_SN = "1001";
    public static final String SET_MN = "1002";
    public static final String GET_TIME = "1011";
    public static final String SET_TIME = "1012";
    public static final String TIME_CALIBRATION_REQ = "1013";
    public static final String SECRET_KEY = "1014";
    public static final String GET_RTD_INTERVAL = "1061";
    public static final String SET_RTD_INTERVAL = "1062";
    public static final String GET_MIN_INTERVAL = "1063";
    public static final String SET_MIN_INTERVAL = "1064";
    public static final String SET_PASSWORD = "1072";

    public static final String REALTIME = "2011";
    public static final String STOP_REALTIME = "2012";
    public static final String RAW_DATA = "2013";
    public static final String RUN_STATUS = "2021";
    public static final String STOP_RUN_STATUS = "2022";
    public static final String DAY = "2031";
    public static final String RUN_TIME_DAY = "2041";
    public static final String MINUTE = "2051";
    public static final String NOISE_ONCE = "2052";
    public static final String HOUR = "2061";
    public static final String STANDARD_CHECK_DATA = "2062";
    public static final String RESTART_TIME = "2081";
    public static final String FURNACE_TEMP = "2111";

    public static final String CALIBRATE = "3011";
    public static final String SAMPLE_NOW = "3012";
    public static final String CLEAN = "3013";
    public static final String COMPARE_SAMPLE = "3014";
    /**
     * 2017 版：上位机下发"超标留样"；2025 版：现场机上传留样信息
     */
    public static final String OVER_LIMIT_SAMPLE = "3015";
    public static final String SET_SAMPLE_PERIOD = "3016";
    public static final String GET_SAMPLE_PERIOD = "3017";
    /**
     * 2017 版叫提取出样时间，2025 版叫提取出样时长（C.44 Stime）
     */
    public static final String GET_SAMPLE_OUT_TIME = "3018";
    public static final String GET_SN = "3019";
    public static final String GET_INFO = "3020";
    public static final String SET_INFO = "3021";
    public static final String SAMPLE_TASK = "3022";
    public static final String START_STANDARD_CHECK = "3024";

    public static final String REQUEST_ACK = "9011";
    public static final String EXEC_RESULT = "9012";
    public static final String NOTIFY_ACK = "9013";
    public static final String DATA_ACK = "9014";
    public static final String HEARTBEAT = "9015";

    // ===== 请求应答 QnRtn =====
    public static final int QN_READY = 1;
    public static final int QN_REJECTED = 2;
    public static final int QN_BAD_PW = 3;
    public static final int QN_BAD_MN = 4;
    public static final int QN_BAD_ST = 5;
    public static final int QN_BAD_FLAG = 6;
    public static final int QN_BAD_QN = 7;
    public static final int QN_BAD_CN = 8;
    public static final int QN_BAD_CRC = 9;
    public static final int QN_UNKNOWN = 100;

    // ===== 执行结果 ExeRtn =====
    public static final int EXE_SUCCESS = 1;
    public static final int EXE_FAILED = 2;
    public static final int EXE_BAD_CONDITION = 3;
    public static final int EXE_TIMEOUT = 4;
    public static final int EXE_BUSY = 5;
    public static final int EXE_FAULT = 6;
    public static final int EXE_NO_DATA = 100;

    private Hj212Commands() {
    }

    public static String qnRtnName(int v) {
        switch (v) {
            case QN_READY:
                return "准备执行请求";
            case QN_REJECTED:
                return "请求被拒绝";
            case QN_BAD_PW:
                return "PW 错误";
            case QN_BAD_MN:
                return "MN 错误";
            case QN_BAD_ST:
                return "ST 错误";
            case QN_BAD_FLAG:
                return "Flag 错误";
            case QN_BAD_QN:
                return "QN 错误";
            case QN_BAD_CN:
                return "CN 错误";
            case QN_BAD_CRC:
                return "CRC 校验错误";
            default:
                return "未知错误";
        }
    }

    public static String exeRtnName(int v) {
        switch (v) {
            case EXE_SUCCESS:
                return "执行成功";
            case EXE_FAILED:
                return "执行失败，但不知道原因";
            case EXE_BAD_CONDITION:
                return "命令请求条件错误";
            case EXE_TIMEOUT:
                return "通讯超时";
            case EXE_BUSY:
                return "系统繁忙不能执行";
            case EXE_FAULT:
                return "系统故障";
            case EXE_NO_DATA:
                return "没有数据";
            default:
                return "未知结果 " + v;
        }
    }

    // ===== 数据标记 xxx-Flag =====

    /**
     * 2017 版数据标记：N 正常、F 停运、M 维护、S 手工输入、D 故障、C 校准、T 超限、B 通讯异常。
     * <p>
     * 2025 版把标记改成最长 3 个字符、区分大小写，分两类：
     * <ul>
     *     <li>自动监测设备标记：N 数据有效、D 故障、C 校准、M 日常维护、T 超量程、Td 关键工况参数故障</li>
     *     <li>生产工况标记：N 正常运行、St 启动（Stc 冷启动、Sth 热启动）、Sd 停炉（机）、B 闷炉、
     *     F 停运 / 停排、Sr 故障 / 事故</li>
     * </ul>
     * 注意 B 在两版里含义不同：2017 版是"通讯异常"，2025 版是"闷炉"，按版本取名称用 {@link #flagName(String, int)}。
     * <p>
     * 这个方法按 2017 版的约定判断：N、S、T、Sr、未标记算有效。2025 版 T 是超量程（无效时段，废气按量程上限修正后有效）、
     * S 已删除、F 停运不参与统计、未标记要按附录 G 判定，这些区别见 {@link Hj212Flags#validity}。
     *
     * @deprecated 不分版本和介质，用 {@link Hj212Flags#validity(String, int, Hj212Flags.Medium)}
     */
    @Deprecated
    public static boolean isValidFlag(String flag) {
        return Hj212Flags.validity(flag, Hj212Packet.VERSION_2017, Hj212Flags.Medium.OTHER) == Hj212Flags.Validity.VALID;
    }

    /**
     * 按协议版本取标记的名称，用原文的叫法（2017 表 8、2025 表 10 / 11），同 {@link Hj212Flags#name}
     */
    public static String flagName(String flag, int version) {
        return Hj212Flags.name(flag, version, Hj212Flags.Medium.OTHER);
    }

    /**
     * 不分版本的简称（B 一律叫通讯异常，T 叫超限）
     *
     * @deprecated B、T、F 在两版里叫法不同，用 {@link Hj212Flags#name(String, int, Hj212Flags.Medium)}
     */
    @Deprecated
    public static String flagName(String flag) {
        if (flag == null) {
            return "未标记";
        }
        switch (flag) {
            case "Td":
                return "关键工况参数故障";
            case "St":
                return "启动";
            case "Stc":
                return "冷启动";
            case "Sth":
                return "热启动";
            case "Sd":
                return "停炉（机）";
            case "Sr":
                return "故障 / 事故";
            case "N":
                return "正常";
            case "F":
                return "停运";
            case "M":
                return "维护";
            case "S":
                return "手工输入";
            case "D":
                return "故障";
            case "C":
                return "校准";
            case "T":
                return "超限";
            case "B":
                return "通讯异常";
            default:
                return "未知标记 " + flag;
        }
    }

    /**
     * 是不是数据上传类命令（2xxx）
     *
     * @deprecated 只看 CN 的第一位，3015、3019、3020 这类同样是上传的命令判断不出来，用 {@link #spec(String, int)}
     */
    @Deprecated
    public static boolean isData(String cn) {
        return cn != null && cn.startsWith("2");
    }

    // ===== 命令表（2025 表 12、2017 表 9） =====

    /**
     * 命令类型：标准把命令分成请求、上传、通知、交互四类
     */
    public enum Kind {
        REQUEST, UPLOAD, NOTIFY, INTERACTION
    }

    /**
     * 谁发这条命令
     */
    public enum Direction {
        /** 只有上位机发给现场机 */
        DOWN,
        /** 只有现场机发给上位机 */
        UP,
        /** 两个方向都有：比如 2011 上位机是取数据（请求），现场机是上传 */
        BOTH
    }

    /**
     * 上位机发出请求后，现场机怎么把数据送回来（看附录 C 的示例）
     */
    public enum ReplyStyle {
        /** 只回 9011、9012，没有数据 */
        NONE,
        /** 数据用请求的 QN：1011、1061、1063、3017、3018、3019 */
        SAME_QN,
        /** 数据用新 QN，和请求的时间段无关 */
        NEW_QN,
        /** 数据用新 QN，请求带 BeginTime / EndTime 时数据的 DataTime 落在时间段内：历史数据、3020 日志 */
        NEW_QN_IN_RANGE
    }

    /**
     * 一个命令在某个版本里的定义
     */
    public static final class Spec {
        public final String cn;
        /** 0 = 2005（按 2017 处理）、1 = 2017、2 = 2025 */
        public final int version;
        public final Direction direction;
        /** 上位机发出时的类型，现场机才发的命令为 null */
        public final Kind downKind;
        /** 现场机发出时的类型，上位机才发的命令为 null */
        public final Kind upKind;
        /** 上位机请求后数据怎么回，只对请求命令有意义 */
        public final ReplyStyle replyStyle;

        Spec(String cn, int version, Kind downKind, Kind upKind, ReplyStyle replyStyle) {
            this.cn = cn;
            this.version = version;
            this.downKind = downKind;
            this.upKind = upKind;
            this.replyStyle = replyStyle;
            this.direction = downKind != null && upKind != null ? Direction.BOTH : downKind != null ? Direction.DOWN : Direction.UP;
        }

        /**
         * 命令类型：两个方向都有时取上位机发出时的类型
         */
        public Kind kind() {
            return downKind != null ? downKind : upKind;
        }

        /**
         * 现场机会主动上传（2xxx、3015、3019、3020 这类）
         */
        public boolean isUpload() {
            return upKind == Kind.UPLOAD;
        }

        @Override
        public String toString() {
            return "Spec{CN=" + cn + ", " + direction + ", 下行=" + downKind + ", 上行=" + upKind + ", 回包=" + replyStyle + '}';
        }
    }

    private static final java.util.Map<String, Spec> SPECS_2017 = new java.util.HashMap<>();
    private static final java.util.Map<String, Spec> SPECS_2025 = new java.util.HashMap<>();

    static {
        Kind q = Kind.REQUEST;
        Kind u = Kind.UPLOAD;
        Kind n = Kind.NOTIFY;
        Kind i = Kind.INTERACTION;
        ReplyStyle none = ReplyStyle.NONE;
        ReplyStyle same = ReplyStyle.SAME_QN;
        ReplyStyle range = ReplyStyle.NEW_QN_IN_RANGE;
        // ---- 2017 表 9（2005 按 2017 处理）----
        spec2017(SET_TIMEOUT, q, null, none);
        spec2017(GET_TIME, q, u, same);
        spec2017(SET_TIME, q, null, none);
        spec2017(TIME_CALIBRATION_REQ, null, n, none);
        spec2017(GET_RTD_INTERVAL, q, u, same);
        spec2017(SET_RTD_INTERVAL, q, null, none);
        spec2017(GET_MIN_INTERVAL, q, u, same);
        spec2017(SET_MIN_INTERVAL, q, null, none);
        spec2017(SET_PASSWORD, q, null, none);
        spec2017(REALTIME, q, u, range);
        spec2017(STOP_REALTIME, n, null, none);
        spec2017(RUN_STATUS, q, u, range);
        spec2017(STOP_RUN_STATUS, n, null, none);
        spec2017(DAY, q, u, range);
        spec2017(RUN_TIME_DAY, q, u, range);
        spec2017(MINUTE, q, u, range);
        spec2017(HOUR, q, u, range);
        spec2017(RESTART_TIME, null, u, none);
        spec2017(CALIBRATE, q, null, none);
        spec2017(SAMPLE_NOW, q, null, none);
        spec2017(CLEAN, q, null, none);
        spec2017(COMPARE_SAMPLE, q, null, none);
        // 2017 的 3015 是上位机下发超标留样，现场机回留样信息（C.34，同 QN）；现场机也能主动上传
        spec2017(OVER_LIMIT_SAMPLE, q, u, same);
        spec2017(SET_SAMPLE_PERIOD, q, null, none);
        spec2017(GET_SAMPLE_PERIOD, q, u, same);
        spec2017(GET_SAMPLE_OUT_TIME, q, u, same);
        spec2017(GET_SN, q, u, same);
        spec2017(GET_INFO, q, u, range);
        spec2017(SET_INFO, q, null, none);
        spec2017(REQUEST_ACK, null, i, none);
        spec2017(EXEC_RESULT, null, i, none);
        spec2017(NOTIFY_ACK, i, i, none);
        spec2017(DATA_ACK, i, i, none);
        // ---- 2025 表 12 ----
        spec2025(SET_TIMEOUT, q, null, none);
        spec2025(HARDWARE_SN, null, n, none);
        spec2025(SET_MN, q, null, none);
        spec2025(GET_TIME, q, u, same);
        spec2025(SET_TIME, q, null, none);
        spec2025(TIME_CALIBRATION_REQ, null, n, none);
        // 表 12 把现场机发的 1014 列为上传命令，附录 C.7 上位机回的是 9013
        spec2025(SECRET_KEY, q, u, none);
        spec2025(GET_RTD_INTERVAL, q, u, same);
        spec2025(SET_RTD_INTERVAL, q, null, none);
        spec2025(GET_MIN_INTERVAL, q, u, same);
        spec2025(SET_MIN_INTERVAL, q, null, none);
        spec2025(SET_PASSWORD, q, null, none);
        spec2025(REALTIME, q, u, range);
        spec2025(STOP_REALTIME, n, null, none);
        spec2025(RAW_DATA, q, u, range);
        spec2025(RUN_STATUS, q, u, range);
        spec2025(STOP_RUN_STATUS, n, null, none);
        spec2025(DAY, q, u, range);
        spec2025(RUN_TIME_DAY, q, u, range);
        spec2025(MINUTE, q, u, range);
        spec2025(NOISE_ONCE, q, u, range);
        spec2025(HOUR, q, u, range);
        spec2025(STANDARD_CHECK_DATA, q, u, range);
        spec2025(RESTART_TIME, null, u, none);
        spec2025(FURNACE_TEMP, null, u, none);
        spec2025(CALIBRATE, q, null, none);
        spec2025(SAMPLE_NOW, q, null, none);
        spec2025(CLEAN, q, null, none);
        // 2025 的 3015 只有现场机上传留样信息
        spec2025(OVER_LIMIT_SAMPLE, null, u, none);
        spec2025(GET_SAMPLE_OUT_TIME, q, u, same);
        spec2025(GET_SN, q, u, same);
        spec2025(GET_INFO, q, u, range);
        spec2025(SET_INFO, q, null, none);
        spec2025(SAMPLE_TASK, q, null, none);
        spec2025(START_STANDARD_CHECK, q, null, none);
        spec2025(REQUEST_ACK, null, i, none);
        spec2025(EXEC_RESULT, null, i, none);
        spec2025(NOTIFY_ACK, i, i, none);
        spec2025(DATA_ACK, i, i, none);
        spec2025(HEARTBEAT, null, i, none);
    }

    private static void spec2017(String cn, Kind down, Kind up, ReplyStyle reply) {
        SPECS_2017.put(cn, new Spec(cn, Hj212Packet.VERSION_2017, down, up, reply));
    }

    private static void spec2025(String cn, Kind down, Kind up, ReplyStyle reply) {
        SPECS_2025.put(cn, new Spec(cn, Hj212Packet.VERSION_2025, down, up, reply));
    }

    /**
     * 查命令表。version 是 Flag 里的版本号：2005（0）按 2017 处理，2025 及以后的版本按 2025 处理。
     *
     * @return 标准里没有的命令（厂家扩展的 8001 之类）返回 null
     */
    public static Spec spec(String cn, int version) {
        return (version >= Hj212Packet.VERSION_2025 ? SPECS_2025 : SPECS_2017).get(cn);
    }

    /**
     * 平台收到现场机这条报文后该回什么应答：{@link #NOTIFY_ACK 9013}、{@link #DATA_ACK 9014}，不用回返回 null。
     * <ul>
     *     <li>只看 Flag 的应答位（D 位），和版本无关：D 位为 0 一律不回</li>
     *     <li>通知类：1001 上传硬件序号、1013 校时请求、1014 获取新密钥（附录 C.7 回的是 9013）、9015 心跳 → 9013</li>
     *     <li>上传和数据响应：2000~2999、3015、3019、3020，以及 1011、1061、1063、3017、3018 的响应 → 9014</li>
     *     <li>9011~9014 交互命令、标准外的命令 → 不回</li>
     * </ul>
     */
    public static String ackFor(Hj212Packet p) {
        String cn = p.getCn();
        if (!p.needAck() || cn == null) {
            return null;
        }
        switch (cn) {
            case HARDWARE_SN:
            case TIME_CALIBRATION_REQ:
            case SECRET_KEY:
            case HEARTBEAT:
                return NOTIFY_ACK;
            case GET_TIME:
            case GET_RTD_INTERVAL:
            case GET_MIN_INTERVAL:
            case OVER_LIMIT_SAMPLE:
            case GET_SAMPLE_PERIOD:
            case GET_SAMPLE_OUT_TIME:
            case GET_SN:
            case GET_INFO:
                return DATA_ACK;
            default:
                return cn.length() == 4 && cn.charAt(0) == '2' ? DATA_ACK : null;
        }
    }
}
