# 更新记录

## 0.2.5

所有模块版本号统一为 0.2.5，只有 `protocol-jt1078` 有改动。

### protocol-jt1078

#### 修复

- 录像列表（0x1205）里有一项起止时间不是合法 BCD 时，整条消息解析失败，平台回「消息有误」，查询录像（0x9205）一直等到超时。改成只跳过坏的那一项并打 WARN，其余录像照常返回；`ResourceList.getSkipped()` 返回跳过的项数

## 0.2.4

所有模块版本号统一为 0.2.4，只有 `protocol-jt1078` 有改动。

### protocol-jt1078

#### 新增

- `H264.detectHevc(nals)`：按参数集认真实编码，H.265 的 VPS / SPS（NAL 头 `40 01` / `42 01`）认成 H.265，H.264 的 SPS（类型 7 + 合法 profile_idc）认成 H.264，没有参数集返回 null

#### 修复

- 终端负载类型填错时画面解不出来：有的终端 H.265 的流标成 98（H.264），按标的类型封装出来的序列头和数据对不上，浏览器报 MediaMSEError。`MediaStream` 改成以参数集为准，没见过参数集时才按负载类型；`payload()` 返回实际编码
- 码流解析器（`Jt1078Inspector`）按参数集列 NAL 类型，负载类型和参数集对不上时标出问题

## 0.2.3

所有模块版本号统一为 0.2.3。

### protocol-core

#### 新增

- PROXY 协议（v1 文本、v2 二进制）：设备经 HAProxy / 云负载均衡（TLS 卸载）接入时拿设备真实地址。`TcpServer.setProxyProtocol(ProxyProtocol.of(trustedProxies, allowDirect, headerTimeoutMillis))`，默认关闭、不设置时和以前完全一样；自己写 `ServerBootstrap` 的用 `ProxyProtocol.install(pipeline)`
  - 只认可信地址（IP 或 CIDR，`Cidr`）发来的 PROXY 头；可信来源的连接必须先发头，没有、格式不对、超时都断开
  - 其他来源按 `allowDirect` 断开或直连，直连发来的 PROXY 头不认
  - v2 LOCAL（负载均衡健康检查）直接关掉
  - PROXY 头读完才往后放行 channelActive：连接数限制按真实 IP 计数，会话、原始报文记录、日志里是真实地址
- `RealAddress.of(channel)` / `ip(channel)` / `proxied(channel)`：取设备真实地址
- 新增依赖 `netty-codec-haproxy`（版本跟 netty-bom）

#### 调整

- 会话、连接数限制、原始报文记录、主动安全附件、1078 收流和对讲、809、HJ 212 激活里的对端地址改用 `RealAddress.of`（没开 PROXY 协议时结果不变）

## 0.2.2

所有模块版本号统一为 0.2.2，只有 `protocol-gb32960` 有改动。

### protocol-gb32960

- 报文解析器 HJ 1239 构造报文时默认 VIN 改为校验位正确的 `LDEMA000900000001`。0.2.1 起登入、登出按 VIN 校验位区分 HJ 1239 和 HJ 1322，原来的默认值校验位不对，用默认值构造的 HJ 1239 登入、登出会被自动识别成 HJ 1322

## 0.2.1

所有模块版本号统一为 0.2.1，只有 `protocol-gb32960` 有改动：HJ 1239 / HJ 1322 按原文再核对一遍，修正字段解析，加强对不规范终端和异常数据的处理。

### protocol-gb32960

#### 修正

- HJ 1239 OBD 故障码总数：原文无效值是 0xFF，以前按 0xFE 判，遇到 0xFF 会当成 255 个故障码，整个实时信息解析失败；现在大于 253 的都当无效（两份标准都适用）
- HJ 1239 / HJ 1322 故障码总数无效时 `faultCountInvalid` 为 true，和 0 个故障区分开；编码也能写出无效值
- 激活信息的公钥按 64 字节二进制读写，以大写十六进制给出（以前当 ASCII 读，二进制公钥会读坏）
- 登入的 ICCID 读流水号后面剩下的全部字节、只留字母和数字：19 位的、补 0 或空格的、照 HJ 1322 表 C.4「起始字节 10」排的都能读对
- HJ 1239 软件标定识别号、CVN：编码按原文不足补字符「0」，整段 0xFF（无效）读出来为空；IUPR、VIN 整段 0xFF 也读为空
- HJ 1239 诊断支持状态、就绪状态：原文没给无效值，按原值给出（以前把 0xFFFF 当无效）
- 数据单元比原文短时（如另一份标准的校时发到了这个端口）不再抛异常，读不到的字段为空

#### 加强

- `GbFrameDecoder` 数据单元长度超过上限（默认 65531，可调小）当假包头跳过，不再一直等
- `Gb32960Server.Builder.idleSeconds` 不设置时按标准：GB/T 32960、HJ 1239 180 秒，HJ 1322 900 秒；新增 `maxDataLength`
- HJ 1239 / HJ 1322 的拆除报警、激活信息没登入也交给监听器（会话为 null）
- `Realtime.stopType`：解析停在了哪个信息类型上（自定义类型没有长度，后面读不了）
- 报文解析器 HJ 1239 / HJ 1322 自动识别：登入、登出、激活这些两个标准一样的数据单元，看识别码的 VIN 校验位区分；实时信息后面跟自定义信息类型的也能认出来

#### 行为变化

| # | 变化 | 依据 |
|---|---|---|
| 1 | `Activation.publicKey` 从 ASCII 字符串改为 128 位十六进制 | 公钥是 SM2 公钥的原始字节 |
| 2 | HJ 1239 `calId`、`cvn` 原样读出，补的字符「0」不去掉；编码补字符「0」 | HJ 1239.3 表 9 |
| 3 | HJ 1239 `diagSupport`、`readiness` 不再把 0xFFFF 读成 null | 原文没给无效值 |
| 4 | HJ 1322 读空闲超时默认 900 秒 | HJ 1322 5.2.5.1 至少每 10 min 传一次 |
| 5 | HJ 1239 / HJ 1322 拆除报警、激活信息没登入也交给监听器 | 终端可能在登入前或没登入时发 |

## 0.2.0

所有模块版本号统一为 0.2.0。本版改动集中在 `protocol-hj212`，按 HJ 212—2017、HJ 212—2025 原文逐条核对后修订；`protocol-gb32960` 补充了 HJ 1322 接入、按原文调整了 HJ 1239（见下）；其他模块只改了版本号。

### protocol-gb32960

- 支持 HJ 1322 非道路移动机械排放远程监控接入
- HJ 1239 按 HJ 1239.3 和 GB 17691 附录 Q 原文调整

### protocol-hj212

#### 新增

- 解析宽进并记录异常：`Hj212Packet.getAnomalies()`（`Hj212Anomaly`，逗号当分隔符、字段名或值前后空格、缺分号、空项、无等号项、重复字段、可疑编码、RF 非 1、MN 为空、超长、小写 CRC 等）、`getItems()`（CP 原始顺序和重复项）、`getRfRaw()`；`Hj212Format.parse(String, ParseOptions)`（`lenient` / `strict` / `legacy`）、`parseHeader(byte[])`
- `Hj212Format.format(Hj212Packet, FormatStyle.ORDERED)` 按原顺序组包；`frame(String, int)`；常量 `STANDARD_MAX_DATA_LENGTH = 1024`、`STANDARD_MAX_CP_LENGTH = 950`
- 命令表 `Hj212Commands.spec(cn, version)`（方向、命令类型、回包方式）和应答规则 `Hj212Commands.ackFor(packet)`
- 加密：`Hj212Crypto.Direction`、`mustEncrypt(cn, direction, version)`、`looksLikeCiphertext(byte[])`；`Hj212Codecs.KeyLookup` 新增默认方法 `mode`、`currentKey`、`onDecrypted`；`Role`、`PlaintextPolicy`、`OversizePolicy` 及对应的 `addTo` 重载；`Hj212KeyEvents`
- 分包：`Hj212Split.SplitMode`、`SplitOptions`、`split(Hj212Packet, SplitOptions)`、`Assembler(long, SplitMode)`、`Assembler.offer`、`Assembler.sweep`、`GroupListener`、`groupKey`；`Hj212Packet.getSplitGroup()`
- 命令下发：`Hj212Request`、`Hj212CommandSender.send(Hj212Request)`、`setRetry(mn, overTime, reCount)`、`setAttributionPolicy`、`setQnGenerator`、`setClock`、`setKeys`、`setKeyEvents`
- 联网激活：`Hj212ActivationHandler`、`Hj212Activation`、`Hj212CommandSender.activate(hardwareSn, newMn)`、`pendingActivations()`
- 数据标记：`Hj212Flags`（名称、有效性、种类、优先级、统计选取）
- 编码字典：`Hj212Factors` 按 2025 版附录 B 全表重建，`get(code, version)`、`all(version)`、`classes(table, version)`、`describe(code)`、`isStandard(code, version)`；`Hj212Versions.toCode2017(code, st)`、`detectVersion(packet)`、`codeTable()`
- `Hj212Server.Builder`：`ackPolicy`、`splitMode`、`splitListener`、`splitTimeout`、`splitSweepInterval`、`plaintextPolicy`、`oversizePolicy`、`activation`、`unactivatedData`、`clock`

#### 行为变化（向原文看齐）及恢复旧行为的办法

| # | 变化 | 依据 | 恢复旧行为 |
|---|---|---|---|
| 1 | `Hj212Server` 收到分包默认逐包交给 Listener，2017 版也不再合并；归组键从 MN/QN/CN 改为 MN/CN/PNUM/DataTime | 两版附录 C 分包示例每包 QN 不同、每包都带 DataTime | `Builder.splitMode(SplitMode.MERGE)` 收齐再合并 |
| 2 | 2017 / 2005 版的新 QN 回包也按设备、命令和时间段归到请求上，标 `requested` | 2017 C.20~C.23、C.47~C.50 回包都是新 QN | 无（`setAttributionPolicy` 只调宽严） |
| 3 | 自动应答按命令表：新增 3015、3019、3020 的 9014，1001、1014 的 9013，2017 版提取回来的数据按 Flag 回 9014；只看 Flag 的应答位，不分版本 | 2025 C.2、C.7、C.46、C.47、C.63，2017 C.39、C.48 | `Builder.ackPolicy(...)` 自定义，`AckPolicy.NONE` 全部不回 |
| 4 | 平台下发的 2xxx、3020 请求不再加密，只有 1014 加密；1014 没有登记密钥时不发、直接失败；明文报文不再清空会话里的密钥 | 6.4.4、附录 C.8 | 无（原文要求）；个别命令要加密可用 `Hj212Request.encryption(ALWAYS)` |
| 5 | 登记为必须加密（`KeyLookup.Mode.REQUIRED`）的设备发来应加密却是明文的报文，默认丢弃；不需要加密的报文 CRC 错时不再试解密 | 6.4.4 | `Builder.plaintextPolicy(PlaintextPolicy.ACCEPT_WITH_ANOMALY)`；只实现 `keys(mn)` 的旧 KeyLookup 按 OPTIONAL 处理，不受影响 |
| 6 | MN 为空不再以空字符串注册会话；未激活数采仪发来 1001、心跳以外的报文默认丢弃并记 `UNACTIVATED_DATA` | 6.8、附录 C.2 | `Builder.unactivatedData(UnactivatedPolicy.DELIVER)` 交给 Listener（会话为临时会话） |
| 7 | 等 9011 的默认超时和重发次数从 5 秒 3 次改为 10 秒 3 次 | 表 1（GPRS、4G） | `setRetry(5, 3)` |
| 8 | 执行超时从"第一次发送起固定计时"改为"从最近一次收到 9011 或回包起算" | 6.2.2 | 无（只会更晚超时） |
| 9 | 解析：包头的逗号当分隔符（2017 C.22 的 `QN=…534,ST=32`），字段值去首尾空白（日志除外），没有等号的项不再进参数表 | 6.3.3、6.3.4 | `Hj212Format.parse(data, ParseOptions.legacy())` |
| 10 | `Hj212Commands.flagName(String, int)` 改用原文叫法（如 2017 版 B 为"与数采仪通讯异常"，2025 版 T 为"超量程"） | 2017 表 8，2025 表 10、表 11 | 用不分版本的 `flagName(String)` |
| 11 | `Hj212Factors.get(code)` 返回 2025 版的名称、单位、小数位（如 a19001 氧含量 N2.2、w21003 N4.3） | 2025 附录 B | `Hj212Factors.get(code, Hj212Packet.VERSION_2017)` 取 2017 版的值 |

另外：
- 1013 带 PolId 时，自动下发的 1012 带同一个 PolId（附录 C.5、C.6）；
- 提取回来的 3015、3019、3020 数据也交给 Listener；
- 服务端定时清理超时没收齐的分包组；
- 组包器逐包交出时只记包号、不留报文（监听器覆盖了 `GroupListener.onComplete(key, parts)` 时才留），新增只给包号的回调 `onCompleted(key, pnum)`；留在内存里的报文合计设上限（默认 64 MB，`Assembler.setMaxBytes`），超了把最老的组按超时处理并计数 `hj212.split.evicted`；超时清理只看队头；
- 已有会话的连接上联网激活：赋码中的新 MN 回 9011 / 9012 时允许换号（旧会话下线、按新 MN 上线）；赋码没成功时撤掉为激活建的会话，同一条连接可以再赋别的 MN。
- 解密：CRC 主要由末尾几个字节决定，CP 末尾不满一组的明文没被加密时，错密钥解出的乱码 CRC 也可能对上；解出来的内容还像密文就算这把密钥不对，可选加密的设备像密文又解不开的也不再当明文收。
- 密码错误的 WARN 日志：同一条连接同一个 MN 只记一次，换着 MN 发的再按时间限频（每 5 秒最多一条）。
- 待激活表按连接分组，收到 1001 只动本连接的记录；全表设上限（默认 1 万条，`Hj212CommandSender.setMaxActivations`），满了新的硬件序号不记、也不交给激活处理器；`activationCount()` 查当前条数。
- 下发命令的参数校验：`Hj212Request.param` / `params` 遇到字段名或值带 `; , = &`、回车换行等控制字符时抛 `IllegalArgumentException`（组包不转义，原样拼进去会变成另一条报文）；老的 `send(mn, cn, params, timeout)` 改为返回失败的 future；新增 `Hj212Format.isSafeField`、`checkField`。现场机校时请求里不合法的 PolId 不再照抄进 1012。`Hj212Format.format` 不做这项检查（它也用来重组收到的报文）。
- `Hj212Server` 的原始报文记录默认关闭（每帧都带明文 PW），要用时 `Builder.rawRecording(true)`；`TcpServer` 本身的默认值不变。

#### 标为过时（保留旧语义，下一个大版本删除）

| 方法 | 替代 |
|---|---|
| `Hj212Crypto.mustEncrypt(String)` | `mustEncrypt(String, Direction, int)` |
| `Hj212Split.split(Hj212Packet, int)`（各包共用原 QN） | `split(Hj212Packet, SplitOptions)` |
| `Hj212Commands.isValidFlag(String)` | `Hj212Flags.validity(flag, version, medium)` |
| `Hj212Commands.flagName(String)` | `Hj212Flags.name(flag, version, medium)` |
| `Hj212Commands.isData(String)` | `Hj212Commands.spec(cn, version)` |

#### 测试

- 两版附录 C 全部报文逐条录入（2025 版 188 条、2017 版 155 条），逐条测试解析、宽进异常、组包、长度和 CRC。
- 逐张表做对话回放；2025 版 37 张表再按加密传输回放一遍。
- 附录 A 的 CRC、SM4 示例逐字节核对。
- 另有应答矩阵、加密策略（含 10 万条随机密文统计）、分包、回包归属、联网激活、数据标记、编码字典、旧接口的专项测试。

原文自身的笔误和矛盾（2017 附录 A 说明文字的 1C08、2017 C.43 的 9011 QN、2025 C.60 回包时间不在请求时段内等），在测试注释里有说明。
