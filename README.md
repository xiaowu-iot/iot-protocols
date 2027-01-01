# iot-protocols

[![QQ](https://img.shields.io/badge/QQ-177183719-12B7F5?logo=tencentqq&logoColor=white)](#联系作者)

物联网和车联网协议库：纯 Java + Netty，**不依赖 Spring，兼容 JDK 8**，可以直接嵌入现有系统。

| 模块 | 协议 | 说明 |
|---|---|---|
| `protocol-core` | — | 底座：转义帧 / 长度帧 / ASCII 帧切帧，半包、粘包、垃圾数据处理，会话管理，指令应答匹配，TCP 服务，收发统计和原始报文记录；**与协议无关的报文解析器接口** |
| `protocol-jt808` | JT/T 808-2011 / 2013 / 2019 | 消息头、分包合包、全部标准消息的编解码，位置附加信息，终端接入服务 |
| `protocol-jt1078` | JT/T 1078-2016 | 音视频信令；码流解包（SIM 卡号 6 / 10 字节自动识别）、帧重组、HTTP-FLV 转封装、声音分发、RTMP 转推、双向对讲 |
| `protocol-adas` | JT/T 808 主动安全（苏标基线 + 粤标等地方标准） | ADAS、DSM、胎压、盲区报警解析，报警标识号长度自动识别；报警附件服务（0x9208 / 0x1210 / 0x1211 / 0x1212 / 0x9212，按偏移拼装、缺口补传） |
| `protocol-jt809` | JT/T 809-2011 / 2019 | 主从双链路、登录和链路保持、数据体加密、断线缓存补报、车辆注册和定位、报警、查岗督办、拍照；上级平台端 |
| `protocol-gb19056` | GB/T 19056 | 行驶记录仪采集命令、数据块解析（经 808 的 0x8700 / 0x0700 传输） |
| `protocol-gb32960` | GB/T 32960、HJ 1239、HJ 1322 | 新能源车、重型车排放、非道路移动机械排放：帧编解码、登入登出心跳校时、实时和补发数据解析，接入服务 `Gb32960Server` |
| `protocol-gb28181` | GB/T 28181-2016 / 2022 | 视频监控联网信令（不含媒体）：SIP 编解码（UDP / TCP）与事务、摘要认证（MD5 / SHA-256）、MANSCDP（心跳、目录分包汇总、设备信息、设备状态、云台 PTZCmd、移动位置订阅与通知）、SDP、平台端 SIP 服务 `Gb28181SipServer`；不用 JAIN-SIP，零额外依赖 |
| `protocol-hj212` | HJ 212-2005 / 2017 / 2025 | 报文解析（宽进并记录异常）、CRC、分包组包、自动应答、命令下发与回包归属；2025 版 SM4 加密（按方向和设备登记）、联网激活、心跳、数据标记，附录 B 编码字典 |
| `protocol-slp` | SLP（示例） | 一个虚构的智能储物柜私有协议，演示怎样从零设计私有二进制协议，见 [PROTOCOL.md](protocol-slp/PROTOCOL.md) |

## 报文解析器

每个协议模块都带一个 `ProtocolInspector`，通过 `META-INF/services` 登记，引了哪些模块就能解析哪些协议：

```java
ProtocolInspectors inspectors = ProtocolInspectors.load();
byte[] data = ProtocolInspectors.parseHex("7E 02 00 ... 7E");
String protocol = inspectors.detect(data).get(0).getId();   // 自动识别，比如 jt808
List<Frame> frames = inspectors.get(protocol).inspect(data);  // 切帧、反转义、校验，输出字段树
```

字段树里每个字段都带字节位置、原始十六进制、解释后的值和发现的问题（长度不对、校验错误……），适合做报文调试工具；
`templates()` / `build()` 可以按模板填字段生成完整报文（帧头尾、转义、校验都算好）。

下图是 jt-platform 里用它做的报文解析页：左边字段树带字节位置，右边点字节反查字段。

![报文解析](docs/screenshots/jt-proto-inspect.jpg)

## 构建

```bash
git clone https://github.com/xiaowu-iot/iot-protocols.git
cd iot-protocols
mvn clean install
```

JDK 8 以上都能构建，产物在 JDK 8 上运行。

## 使用

还没有发布到 Maven 中央仓库，可以先 `mvn install` 到本地，或者通过 [JitPack](https://jitpack.io) 引用：

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependency>
    <groupId>com.github.xiaowu-iot.iot-protocols</groupId>
    <artifactId>protocol-jt808</artifactId>
    <version>版本号（tag）</version>
</dependency>
```

0.x 版本接口可能还会调整，1.0 之后保持兼容。

## 工作流程

下面是各协议在这个库里的处理流程，类名、方法名和代码一致。图用 Mermaid 写，GitHub 上直接显示成图。

### 1. 总体分层

所有协议共用同一套底座：一条 TCP 连接进来，先经过底座的公共环节，再进各协议自己的切帧、解码和业务处理；平台下发指令走反方向，用"流水号 / 应答匹配"把异步的应答对回到调用方。

```mermaid
flowchart TB
    D["设备 / 终端 / 下级平台"]

    subgraph UP["上行：设备 → 平台"]
        direction TB
        S["TcpServer（epoll / NIO）"] --> I["IdleStateHandler：读空闲判离线"]
        I --> ST["IoStats：连接数、流量"]
        ST --> RAW["RawMessageRecorder：原始报文，每台最近 20 条"]
        RAW --> F["协议切帧：转义帧 / 长度帧 / ASCII 帧"]
        F --> M["消息解码：校验、消息头、消息体"]
        M --> H["协议服务 Handler：注册鉴权、应答、会话"]
        H --> L["Listener：交给平台 / 网关"]
    end

    subgraph DOWN["下行：平台 → 设备"]
        direction TB
        CS["CommandSender.send"] --> PR["PendingRequests：按 设备号+流水号 先登记，带超时"]
        PR --> E["消息编码、转义、加校验"]
        E --> W["写出"]
        R["设备应答"] --> PR2["按流水号 / 消息类型对回"]
        PR2 --> OK["CompletableFuture 完成（或超时失败）"]
    end

    D -->|TCP 字节流| S
    W --> D
    H -->|是应答| R
    H --> SM["SessionManager：设备号 → 连接"]
```

底座的几条通用规则：

- **坏数据不断连接**：校验错、长度不对的帧丢掉并计数（`CodecStats`），日志限流，连接保留。
- **半包粘包**：切帧器只认完整的帧，不完整的留在缓冲区里等下一次读；帧长有上限，超长直接丢。
- **会话**：鉴权（或第一条合法数据）之后才有会话；同一设备号在新连接上线时关闭旧连接。212 默认一条连接只认第一个通过校验的 MN，换了 MN 的数据直接丢弃（防冒用），可以关掉。
- **连接防护**：可以配总连接数、单个 IP 连接数的上限，超过的新连接直接断开；808 连上之后限定时间（默认 60 秒）内不鉴权就断开。
- **应答匹配**：下发时先登记再发送，应答按"设备号 + 流水号"（或按消息类型）对回；超时、发送失败都会让调用方立刻拿到结果。
- **原始报文记录可关**：`TcpServer.setRawRecording(false)`（各服务的 Builder 里是 `rawRecording(false)`），上层自己记录原始报文时关掉，省一份内存；默认打开。
- **端口 0**：配置成 0 时由系统分配端口，`getPort()` 启动后返回实际绑定的端口。
- **PROXY 协议**：设备走 TLS 时一般在 HAProxy / 云负载均衡上卸载 TLS，平台看到的对端是负载均衡。`TcpServer.setProxyProtocol(ProxyProtocol.of(可信地址, 是否允许直连, 超时))` 打开后，来自可信地址的连接先读 PROXY 头（v1 文本、v2 二进制自动识别），读完才往后放行 channelActive，连接数限制、会话、原始报文记录看到的都是设备真实地址；没有或读不出 PROXY 头的连接断开，健康检查（v2 LOCAL）直接关掉。真实地址用 `RealAddress.of(channel)` 取，没开时就是 `channel.remoteAddress()`。自己写 `ServerBootstrap` 的服务在 `initChannel` 最后调 `proxyProtocol.install(pipeline)`。默认关闭。
- **虚拟线程**：启停、809 链路这些要等待的地方不用 Netty 的 `sync()` / `await()`（内部是 `synchronized` + `Object.wait`，JDK 21~23 上会钉住载体线程），改用 `NettyFutures` 和 `ReentrantLock`。

### 2. JT/T 808

#### 2.1 终端接入时序

```mermaid
sequenceDiagram
    autonumber
    participant T as 终端
    participant H as Jt808ServerHandler
    participant A as Jt808AuthService
    participant SM as SessionManager
    participant L as Listener（平台）

    T->>H: TCP 连接
    Note over H: sessions.connected 发出"连接"事件
    Note over H: 开始计时：60 秒内没鉴权成功就断开
    T->>H: 0x0100 终端注册
    H->>A: register（车牌、厂商、终端 ID）
    A-->>H: 结果 + 鉴权码
    H-->>T: 0x8100 注册应答（带鉴权码）
    T->>H: 0x0102 终端鉴权
    H->>A: authenticate
    alt 鉴权码正确
        H->>SM: register（设备号 → 连接，旧连接被踢下线）
        H-->>T: 0x8001 通用应答 成功
    else 鉴权码不对
        H-->>T: 0x8001 通用应答 失败
    end
    loop 心跳间隔
        T->>H: 0x0002 心跳
        H-->>T: 0x8001
    end
    T->>H: 0x0200 位置汇报
    H->>L: onMessage
    L-->>H: 处理完成（CompletionStage）
    H-->>T: 0x8001 成功（处理失败不回，终端会重发）
    Note over T,H: 读空闲超过 3 个心跳周期：判定离线，关闭连接，发"断开"事件（原因：心跳超时）
```

#### 2.2 上行解码流水线

```mermaid
flowchart TD
    A["TCP 字节流"] --> B["EscapedDelimiterFrameDecoder<br/>按 7E 切帧，7D 02→7E、7D 01→7D 反转义"]
    B -->|超长 / 转义非法| X1["丢弃并计数"]
    B --> C["Jt808MessageDecoder：BCC 校验"]
    C -->|校验失败| X1
    C --> D["读消息头"]
    D --> E{"消息体属性 bit14<br/>是 2019 版？"}
    E -->|是| V19["按 2019 版：协议版本号 + 10 字节手机号"]
    E -->|否| V13{"这条连接<br/>记过 2011 版？"}
    V13 -->|是| V11["按 2011 版"]
    V13 -->|否| V1["按 2013 版"]
    V19 --> F["消息体长度和属性一致？"]
    V11 --> F
    V1 --> F
    F -->|否| X1
    F --> G{"分包？"}
    G -->|否| J["BodyDecoders 按消息 ID 解消息体"]
    G -->|是，连接还没鉴权| X1
    G -->|是| SA["SubpackageAssembler<br/>每连接最多 4 组、8MB，60 秒过期"]
    SA -->|没收齐| FR["分包标记 → 每一包回 0x8001"]
    SA -->|收齐| J
    J -->|成功| K["Jt808Message → Handler"]
    J -->|字段和协议不符| MAL["消息有误标记 → 回 0x8001 结果 2"]
```

版本识别补充：2011 和 2013 版的消息头完全一样，只能靠注册消息 0x0100 的长度区分（2011 版的制造商 ID、终端型号更短）。认出 2011 版后记在连接上，之后这条连接的消息都按 2011 版解；终端重连后直接鉴权的，按注册时记在档案里的版本处理。

RSA 加密（消息体属性 bit10）：终端用 0x0A00 上报自己的公钥，平台回 0x8001 并用 0x8A00 下发平台公钥；之后终端发来的加密消息体用平台私钥解开，平台下发的消息可以选择用终端公钥加密（0x8A00 本身不加密）。RSA 1024、PKCS#1 填充，明文按 117 字节分块；标准没写死分块方式，对接前和终端厂家核对。平台密钥对要持久化保存。

#### 2.3 平台下发指令

```mermaid
flowchart TD
    A["业务调用 Jt808CommandSender.send<br/>（设备号、消息 ID、消息体、超时）"] --> B{"设备在线？"}
    B -->|否| X["立刻失败：DeviceOfflineException"]
    B -->|是| C["会话分配流水号"]
    C --> D["PendingRequests.register<br/>先登记再发送"]
    D --> E{"消息体超过 1023 字节？"}
    E -->|否| F["编码一帧 → 转义 → 发送"]
    E -->|是| G["sendLarge：自动分包，按窗口发送<br/>（默认同时 8 包在途，收到 0x0001 再发后面的）<br/>每包缓存，供终端补传"]
    F --> W{"等应答"}
    G --> W
    W -->|0x0001 通用应答<br/>按应答流水号匹配| OK["future 完成：结果码"]
    W -->|0x0104 / 0x0201 / 0x0107 等<br/>按消息类型匹配| OK
    W -->|超时| TO["future 失败：TimeoutException"]
    G -. 终端发 0x0005 补传请求 .-> R["按包序号重发缺的分包"]
```

- 终端应答（0x0001、0x0104、0x0201、0x0107……）默认只交给等它的调用方；`Jt808Server.builder().notifyResponses(true)` 后，匹配完也交给 `Jt808MessageListener`，方便记录指令执行结果（包括没人等的迟到应答）。
- `pipelineCustomizer(p -> ...)` 可以往流水线里插自己的 Handler，比如 `p.addAfter("jt808FrameDecoder", "frameTap", tap)` 做帧级旁路记录。

#### 2.4 电子围栏的 2019 版字段

设置区域 / 路线（0x8600 ~ 0x8606）在 2019 版多了：区域项末尾的夜间最高速度（区域属性 bit1 为 1 才有）、名称长度 WORD + 名称；路线是每个拐点末尾的路段夜间最高速度和路线末尾的名称。编解码按消息头的版本决定带不带这些字段，发给 2013 版终端时不编码，不会错位（字段位置以标准原文为准）。

0x0608 查询区域应答里有多个区域或路线时全部解析：`AreaQuery.Response.getItems()` / `getAreas()` / `getRoutes()`，`getData()` 仍然是第一个。

### 3. JT/T 808 主动安全（报警附件）

```mermaid
sequenceDiagram
    autonumber
    participant T as 终端
    participant P as 808 接入（平台）
    participant AS as 附件服务 AttachmentServer
    participant L as 平台（AttachmentListener）

    T->>P: 0x0200 位置，附加信息 0x64~0x67 带报警标识（AlarmMark）
    P->>P: 解析 ADAS / DSM / 胎压 / 盲区报警，附件数大于 0
    P->>T: 0x9208 报警附件上传指令（附件服务地址、端口、报警标识、报警编号）
    T->>AS: 连接附件端口（同一端口里 7E 帧和 30 31 63 64 数据帧混传）
    T->>AS: 0x1210 报警附件信息（报警编号、文件列表）
    AS-->>T: 0x8001
    loop 每个文件
        T->>AS: 0x1211 文件信息（文件名、类型、大小）
        Note over AS: 只收 0x1210 列出且大小一致的文件<br/>每连接同时最多 2 个，全局在途字节有上限
        AS-->>T: 0x8001
        T->>AS: 文件数据帧（30 31 63 64 + 文件名 + 偏移 + 数据）
        Note over AS: 按偏移写入，记录收到的区间
        T->>AS: 0x1212 文件上传完成
        alt 有缺口
            AS-->>T: 0x9212 补传（最多 255 段：偏移 + 长度）
            T->>AS: 补传缺的数据帧，再发 0x1212
        else 收齐
            AS-->>T: 0x9212 完成
            AS->>L: onFile（报警编号、文件、数据）
        end
    end
    AS->>L: onAllFiles（0x1210 列出的文件全部收齐）
```

苏标、粤标的区别主要在终端 ID 长度（7 / 30 字节），报警标识号因此是 16 / 39 字节，解码时按长度自动识别，平台下发 0x9208 时跟着终端上报的格式走（`Dialect`）。

- **先存储、再回完成**：上图是同步回调 `AttachmentListener`，先回 0x9212 完成再交给平台，存储失败附件就丢了。用 `AttachmentServer.builder().asyncListener(...)`，回调返回 `CompletionStage`，存储成功才回 0x9212 完成；失败回 0x9212 补传整个文件，终端从头重传。
- **可配置**：Builder 里有端口、空闲超时、IO 线程数、单文件上限、数据帧上限、全局在途字节上限、连接上限。
- **扩展登记**：`AttachmentServer` 创建时自动调用 `ActiveSafetyExtension.register()`（附件端口不登记就解不了 0x1210~0x1212）；808 接入服务上的 0x64~0x67 报警附加信息仍要在启动前显式调用一次，因为登记会改变 0x0200 附加信息的解析结果。


### 4. JT/T 1078 音视频

#### 4.1 组件

信令走 808 的连接，音视频走单独的媒体端口，两条路在平台的 `VideoService` 汇合。

```mermaid
flowchart TB
    UI["① 浏览器：点播放"] -->|"POST /api/video/play"| VS["② 平台 VideoService<br/>流标识、播放令牌、登记期待推流"]
    VS -->|"③ 0x9101 实时 / 0x9201 回放（走 808 连接）"| T["终端"]
    T -->|"④ RTP 码流（实时 7615 / 回放 7616）"| PD

    subgraph MEDIA["媒体服务 MediaServer"]
        direction TB
        PD["Jt1078PacketDecoder<br/>找帧头 30 31 63 64，识别 SIM 卡号 6 / 10 字节"] --> IH["IngestHandler<br/>推流鉴权，登记推流者"]
        IH --> FA["FrameAssembler<br/>分包重组成帧（视频、音频分开拼）"]
        FA --> MS["MediaStream<br/>拆 NAL、序列头、封装 FLV、GOP 缓存、分发"]
        MS --> HTTP["HttpFlvHandler（7617）<br/>校验播放令牌，chunked 输出 FLV"]
        IH -.->|"publish / unpublish"| HUB["StreamHub<br/>谁在推、谁在看、引用计数<br/>宽限期 30 秒、等推流 20 秒"]
        HUB -.->|"开始推流（可选）"| RTMP["RtmpPublisher<br/>旁听观看者，不算人数"]
        HTTP -.->|"subscribe / unsubscribe"| HUB
    end

    HTTP -->|"⑤ HTTP-FLV"| PL["浏览器 mpegts.js 播放"]
    RTMP -->|"RTMP（可选）"| ZLM["ZLMediaKit / SRS / CDN<br/>再转 HLS、WebRTC、RTSP"]
    ZLM -->|"FLV、HLS、RTSP、WebRTC"| X3["第三方播放器、其他系统、大量观众"]
    HUB -.-> IDLE["⑥ 没人看了（宽限期到）或等不到推流：<br/>StreamHub.onIdle → VideoService 通过 808 下发 0x9102 / 0x9202 关闭"]
```

- **SIM 卡号长度自动识别**：优先看包尾是不是正好接着下一个帧头；第一个包单独到达时不再干等，一种长度的包完整、卡号是合法 BCD、通道号在 1~37、另一种长度已经说不通，就直接用前一种。
- **不起 HTTP 端口**：`httpPort` 传 `MediaServer.NO_HTTP`，FLV 由自己的 Web 服务通过 `hub().subscribe` 分发；`livePort()` / `httpPort()` 返回实际端口。
- **流标识**：`setStreamKeyFunction((包, 是否回放) -> ...)` 自定义，默认 `手机号_通道`、回放加 `_pb`。
- **FLV 头**：新观看者的 FLV 文件头没写进去时，等下一个关键帧，按"文件头 → 序列头 → 关键帧"的顺序补发，不会先收到画面。
- `StreamHub(宽限期, 等推流, Clock)` 可以注入时钟，配合 `checkTimeouts()` 测试超时；`MediaStream.setPublishing` 已公开。

#### 4.2 实时视频时序

```mermaid
sequenceDiagram
    autonumber
    participant B as 浏览器
    participant VS as 平台 VideoService
    participant T as 终端
    participant MS as 媒体服务
    participant HUB as StreamHub

    B->>VS: 点播放（车辆、通道、主/子码流）
    VS->>VS: key = 手机号去前导 0 + "_" + 通道号，签发（或复用）播放令牌
    alt 这路流已经在推
        VS-->>B: 播放地址（alreadyStreaming）
    else 没在推
        VS->>VS: 登记"期待推流"（2 分钟内有效）
        VS->>T: 0x9101 实时音视频请求（媒体服务地址、端口、通道、码流）
        T-->>VS: 0x0001 通用应答
        VS-->>B: 播放地址 /live/{key}.flv?token
    end
    B->>MS: GET 播放地址
    MS->>VS: allowPlay（令牌、key、有效期）
    MS->>HUB: subscribe（取消空闲计时，没推流就记下开始等的时间）
    MS-->>B: FLV 文件头（有序列头和 GOP 就马上补发：秒开）
    T->>MS: 连接媒体端口，推 RTP 包
    MS->>VS: allowPublish（期待推流，或者有人在等的断线重连）
    MS->>HUB: publish（登记推流者，旧推流连接被踢掉）
    loop 每个 RTP 包
        MS->>MS: 重组成帧 → FLV tag → 发给每个观看者
    end
    MS-->>B: FLV 视频 tag（慢的观看者跳到下一个关键帧）
    B->>MS: 关闭页面（连接断开）
    MS->>HUB: unsubscribe，观看人数变成 0
    Note over HUB: 宽限期 30 秒内有人再来就继续看
    HUB->>HUB: 30 秒后仍没人看：从登记处删除这路流
    HUB->>VS: onIdle
    VS->>T: 0x9102 关闭音视频传输
    Note over MS: 终端还在推的数据会被丢弃，推流连接被断开
```

#### 4.3 一路流的生命周期

```mermaid
stateDiagram-v2
    state "等终端推流" as Waiting
    state "推流中、有人看" as Playing
    state "推流中、没人看（宽限期）" as NoViewer
    state "推流断开、有人在等" as Reconnect
    state "关闭" as Closed

    [*] --> Waiting: 浏览器先来（subscribe）
    [*] --> NoViewer: 终端先推上来（publish，没人看）
    Waiting --> Playing: 终端推流（publish）
    Waiting --> Closed: 等了 20 秒没推上来（sweep，触发 onIdle）
    Playing --> NoViewer: 最后一个观看者离开
    NoViewer --> Playing: 宽限期内有人再来
    NoViewer --> Closed: 宽限期 30 秒到（onIdle → 0x9102）
    Playing --> Reconnect: 推流连接断开
    Reconnect --> Playing: 终端重连推流（允许，不用重发 0x9101）
    Reconnect --> Closed: 20 秒没重连上
    Playing --> Closed: 回放放完（_pb 流推流断开）
    Closed --> [*]
```

#### 4.4 一帧的处理（MediaStream.onFrame）

```mermaid
flowchart TD
    A["FrameAssembler 交出一帧"] --> B{"视频？"}
    B -->|音频| X["G.711A/U、ADPCM 解成 16 位 PCM；AAC 去掉海思头原样转发<br/>发给 /live/{流}.audio 的收听者（写不进去就丢这一块）"]
    B -->|视频| C["H264.split：按起始码拆 NAL"]
    C --> C2["H264.detectHevc：按参数集认编码（VPS 40 01 是 H.265，SPS 67 + profile 是 H.264）<br/>终端负载类型填错时以参数集为准，没有参数集的帧沿用上次认出的编码"]
    C2 --> D["FlvMuxer.sort：分拣 SPS / PPS / VPS 和图像 NAL"]
    D --> E["时间戳：包里是显示时间 PTS，减去首帧时间<br/>有 B 帧时按最大回退量估算重排延迟：DTS = PTS − 延迟（严格递增），CTS = PTS − DTS<br/>倒退超过 1 秒或跳变超过 10 秒，按上一帧 +40ms 续上"]
    E --> F{"SPS / PPS 变了？<br/>（H.265 还要有 VPS）"}
    F -->|是| G["重建序列头（AVC / HEVC），发给所有观看者"]
    F -->|否| H
    G --> H["封装 FLV 视频 tag"]
    H --> I{"关键帧？"}
    I -->|是| J["清空 GOP 缓存，从这一帧开始重新缓存"]
    I -->|否| K["追加到 GOP（超过 300 帧或 16MB 整组清空）"]
    J --> L["分发：每个观看者一份引用（retainedDuplicate，不拷贝）"]
    K --> L
    L --> M{"观看者写缓冲超过高水位？"}
    M -->|是| N["这个观看者跳过后面的帧，等下一个关键帧"]
    M -->|否| O["写出"]
```

#### 4.5 录像回放的不同之处

- 先用 0x9205 查终端里的录像，终端用 0x1205 回资源列表（可能分包）。
- 回放下发 0x9201（推到回放端口 7616），流标识后面加 `_pb`，和同一通道的实时视频分开。
- 每次点回放都重新下发 0x9201；同一个 `_pb` 有新的推流连接时，旧的被踢掉。
- 终端放完这段录像会断开推流连接，平台随即结束这路流；没人看时下发 0x9202 停止回放。

#### 4.6 RTMP 转推（可选）

需要 HLS、WebRTC、RTSP，或者观众很多要走 CDN 时，不自己实现这些协议，把流用 RTMP 推给 ZLMediaKit、SRS 或 CDN，由它们分发。RTMP 客户端是自己写的（Netty，不引入新依赖）：

```java
RtmpRelay relay = RtmpRelay.template("rtmp://127.0.0.1:1935/live/{key}?secret=xxx");
hub.addPublishHook(relay::attach);   // 终端开始推流时自动转推，流关闭时跟着停
```

```mermaid
sequenceDiagram
    autonumber
    participant HUB as StreamHub
    participant P as RtmpPublisher
    participant S as ZLMediaKit / SRS
    participant MS as MediaStream

    HUB->>P: 终端开始推流（publish hook）
    P->>S: TCP 连接，简单握手 C0 C1 → S0 S1 S2 → C2
    P->>S: Set Chunk Size 4096，connect（app、tcUrl）
    S-->>P: _result
    P->>S: releaseStream、FCPublish、createStream
    S-->>P: _result（消息流 ID）
    P->>S: publish（流名带鉴权参数）
    S-->>P: onStatus NetStream.Publish.Start
    P->>MS: 以"旁听"身份加入（不算观看人数）
    MS-->>P: 序列头 + 整组画面（GOP），对端马上能出图
    loop 每一帧
        MS-->>P: FLV tag
        P->>S: 视频（类型 9）/ 音频（类型 8），数据就是 FLV tag 的数据部分
    end
    Note over P,S: 对端断开：2、4、8……最长 30 秒重连，重连后重新从关键帧开始
    MS-->>P: 流关闭（没人看、终端停推）→ 断开，不再重连
```

- 声音：G.711 原样发（FLV 编码 7 / 8，ZLMediaKit 支持），ADPCM 先解码再转成 G.711A，AAC 去掉 ADTS 头、先发 AudioSpecificConfig
- 转推跟着平台的按需拉流走：平台里有人看、终端在推才会转推；转推本身不让流一直开着
- 对端收得慢时丢帧到下一个关键帧，不影响平台自己的观看者
- 已和 ZLMediaKit（2026-10 master 版）联调：识别为 H.264 + PCMA，FLV、HLS 都能拉到，对端重启后几秒内自动重连。网页里的 FLV / HLS 播放器不认 G.711，播放 ZLMediaKit 的 FLV 时要设 `hasAudio: false`，要声音走 WebRTC；也可以 `RtmpRelay.setAudio(false)` 只推画面

#### 4.7 双向对讲

平台下发 0x9101（数据类型 2 双向对讲，通道一般是 36），终端用这个通道推声音上来；平台的声音从**同一条推流连接**发回终端。浏览器用 WebSocket 连 `/talk/{流}?token=…`。

```mermaid
sequenceDiagram
    autonumber
    participant B as 浏览器
    participant P as 平台 VideoService
    participant T as 终端
    participant M as 媒体服务（TalkSession）

    B->>P: 开始对讲（车辆）
    P->>T: 0x9101 数据类型 2（对讲通道）
    P-->>B: 对讲地址 /talk/{流}?token
    B->>M: WebSocket 握手（校验令牌）
    T->>M: 连上推流端口，推 G.711 / ADPCM / AAC 声音
    loop 通话中
        B->>M: 麦克风 PCM（16 位 8000 Hz，回声消除）
        M->>T: 每 40 毫秒一个 1078 音频包（G.711A，默认带海思头）
        T->>M: 车上的声音
        M-->>B: 解码后的 PCM（和监听同一套分块格式）
    end
    B->>M: 关闭 WebSocket
    Note over M,P: 对讲算一个观看者；没人了等 30 秒，平台下发 0x9102 控制指令 4（关闭对讲）
```

- `MediaServer.sendAudio(流, G.711A)`：往终端发声音；`setTalkHisiHeader(false)` 去掉海思头（终端播出来是杂音时试试）
- 终端只支持 μ 律或 ADPCM 时：`AudioCodec.pcmToUlaw` / `pcmToImaAdpcm` 编码，再用 `sendAudio(流, 负载类型, 数据)` 发
- 浏览器只在 https（或 localhost）下允许使用麦克风

### 5. JT/T 809 上下级平台

#### 5.1 链路建立与转发

```mermaid
sequenceDiagram
    autonumber
    participant L as 下级平台（我们）
    participant U as 上级平台（监管）

    Note over L: 先监听从链路端口，再连主链路
    L->>U: 主链路 TCP 连接
    L->>U: 0x1001 主链路登录（用户名、口令、从链路 IP 和端口）
    U-->>L: 0x1002 登录应答（结果、校验码）
    Note over L: 30 秒没收到 0x1002 就断开重连
    U->>L: 从链路 TCP 连接
    U->>L: 0x9001 从链路登录（带回校验码）
    Note over L: 接入码、校验码都对上才算登录<br/>没登录的从链路连接发别的消息直接断开
    L-->>U: 0x9002 从链路登录应答
    loop 链路保持
        L->>U: 0x1005
        U-->>L: 0x1006
        U->>L: 0x9005
        L-->>U: 0x9006
    end
    L->>U: 0x1200 / 0x1201 车辆注册（第一次转发时）
    L->>U: 0x1200 / 0x1202 实时定位
    L->>U: 0x1400 / 0x1402 报警信息
    U->>L: 0x9300 / 0x9301 查岗
    Note over L: 不自动回答，等值班人员在页面上回答
    L->>U: 0x1300 / 0x1301 查岗应答
    U->>L: 0x9400 / 0x9401 报警督办
    L->>U: 0x1400 / 0x1401 督办应答
    U->>L: 0x9500 / 0x9502 车辆拍照
    L->>U: 0x1500 / 0x1502 拍照应答（经 808 让终端拍照后回传）
    U->>L: 0x9101 接收定位数量通知（对账）
```

#### 5.2 断线与补报

```mermaid
flowchart TD
    A["要转发一个定位"] --> B{"主链路已登录<br/>且写缓冲没积压？"}
    B -->|是| C["0x1202 实时定位"]
    B -->|否| D["进缓存队列（最多 1 万条，满了丢最早的）"]
    E["主链路断开 / 3 个保持周期没收到数据"] --> F["关闭连接，指数退避重连<br/>3、6、12、24、48、60 秒"]
    F --> G["重新登录成功，退避清零"]
    G --> H["startResend：每 200ms 取一批"]
    H --> I["同一辆车的点 5 个一组，0x1203 补报"]
    I -->|中途又断了| J["这一批没发的全部放回队列头"]
    D --> H
```

数据体加密：每条消息随机一个密钥，按 M1、IA1、IC1 做伪随机异或；2019 版数据头多 8 字节 UTC 时间戳（30 字节）。

- **帧长上限**：默认 4MB（以前 64KB，0x1502 拍照应答整张照片在一帧里，大照片收齐之前就被丢了），`Jt809Codecs.addTo(…, maxFrameLength)` 或平台类的 `setMaxFrameLength` 可改。
- **链路通知和从链路动态信息**：0x1007 / 0x1008 / 0x9007 / 0x9008（`LinkBodies.LinkInform`）、0x9003（`DownDisconnectReq`）、0x9004、0x9200（`ExgMsg.decodeDown`，解析 0x9202~0x9204）。默认解码器保持原来的行为（这些消息是原始字节），`addTo(…, maxFrameLength, true)` 才解析；`Jt809LowerPlatform` / `Jt809UpperPlatform` 内部已经打开。
- **下级平台**：自己不处理的业务和子业务交给 `Callbacks.onUnhandled`；`sendMain(业务类型, 数据体)` 通过主链路发任意业务消息；收到 0x9003 自动回 0x9004。
- **上级平台（模拟）**：`addLower(用户名, 口令, 链路参数)` 接多个下级平台，按接入码区分（加密参数各自独立）；从链路断开或连不上时通过主链路发 0x9007，并按 3、6、12……最长 60 秒退避重连；`dropDownLink` 可以模拟从链路故障。


### 6. GB/T 32960 新能源车 / HJ 1239 重型车排放 / HJ 1322 非道路移动机械

三个标准切包方式一样（`##` 开头、按长度切包、BCC 校验，24 字节头），各开一个端口，帧头有两种排布：

```
GB/T 32960       ：## | 命令标识 1 | 应答标志 1 | VIN 17 | 加密方式 1 | 长度 WORD | 数据单元 | BCC
HJ 1239 / HJ 1322：## | 命令单元 1 | VIN / 机械环保代码 MEIN 17 | 终端软件版本号 1 | 加密方式 1 | 长度 WORD | 数据单元 | BCC
```

HJ 1239 / HJ 1322 的帧头按 GB 17691—2018 附录 Q 表 Q.2（`GbFrame.Header.GB17691`），没有应答标志。

```mermaid
sequenceDiagram
    autonumber
    participant V as 车载终端
    participant P as 平台

    V->>P: 0x01 车辆登入（采集时间、流水号、ICCID）
    P-->>V: 0x01 应答标志 01 成功（带回请求的时间）
    loop 每 10~30 秒
        V->>P: 0x02 实时信息上报（整车、电机、位置、极值、报警、单体电压、温度）
        Note over P: 不应答，按信息类型逐个解析，自定义类型按长度跳过
    end
    V->>P: 0x03 补发信息上报（盲区数据）
    V->>P: 0x07 心跳
    P-->>V: 0x07 成功
    V->>P: 0x08 终端校时
    P-->>V: 平台当前时间（北京时间）
    V->>P: 0x04 车辆登出
    P-->>V: 0x04 成功
```

上图是 GB/T 32960。应答标志：0xFE 表示请求，0x01 成功、0x02 错误、0x03 VIN 重复。按 VIN 和车辆档案对应，同一辆车的 808 定位和 32960 数据合在一起。

接入服务 `Gb32960Server`，用法和 `Jt808Server` 一样（端口、空闲超时、连接上限、监听器、`loginFilter` 登入校验），三个标准用同一个类：

```java
Gb32960Server gb = Gb32960Server.builder().port(32960).loginFilter((vin, f) -> 档案里有).listener((session, frame) -> ...).build();
Gb32960Server hj = Gb32960Server.builder().dialect(Gb32960Server.Dialect.HJ1239).port(1239).listener(...).build();
Gb32960Server mach = Gb32960Server.builder().dialect(Gb32960Server.Dialect.HJ1322).port(1322).listener((session, frame) -> {
    if (frame.command == Hj1322.REALTIME) {
        Hj1322.Realtime r = Hj1322.Realtime.decode(frame.data);   // r.position、r.stream.noxDown、r.stats.avgPower ……
    }
    return CompletableFuture.completedFuture(null);
}).build();
```

登入后才有会话（按 VIN / MEIN）。GB/T 32960 的登入、登出、心跳、校时在监听器返回的 future 成功后应答，失败不回、等终端重发；
HJ 1239 / HJ 1322 没有应答标志，只有校时回平台当前时间，登出处理成功后结束会话。
HJ 1239 / HJ 1322 的拆除报警、激活信息没登入也交给监听器（会话为 null，识别码是终端自报的）。
读空闲超时不设置时按标准：GB/T 32960、HJ 1239 180 秒，HJ 1322 900 秒（原文要求至少每 10 分钟传一次）。

| | HJ 1239（HJ 1239.3—2021） | HJ 1322（HJ 1322—2023 附录 C） |
|---|---|---|
| 识别码 | VIN | 机械环保代码 MEIN |
| 命令 | 0x01 登入、0x02 实时、0x03 补传、0x04 登出、0x05 校时、0x06 拆除报警、0x07 激活、0x08 激活应答（下行） | 0x01 登入、0x02 实时、0x03 补传、0x04 登出、0x05 拆除报警、0x06 校时、0x07 激活、0x08 激活结果应答（下行） |
| 实时信息 | 发送时间 + 流水号 + [信息类型 + 采集时间 + 信息体] × m + 签名 | 发送时间 + 流水号 + 定位信息 9 字节 + [信息类型 + 采集时间 + 信息体] × m + 签名 |
| 信息类型 | 0x01 OBD、0x02 DPF/SCR（含位置、里程）、0x03 / 0x05 TWC（无 / 有 NOx 传感器）、0x04 混动、0x80 补充数据流 | 0x01 排放控制诊断、0x02 DPF/SCR（含 EGR 阀开度）、0x03 TWC、0x04 统计值 |
| 定位状态位 | bit1 南纬、bit2 西经 | bit1 西经、bit2 南纬、bit3 终端与机械断开 |

数据单元 `Gb32960.Login` / `Logout` / `heartbeat()` / `TimeSync`、`Hj1239.Login` / `Realtime` / `RemovalAlarm` / `Activation`、`Hj1322.*`。
无效值（0xFF / 0xFFFF）解出来是 `null`；故障码总数无效（HJ 1239 0xFF、HJ 1322 0xFE）时 `faultCountInvalid` 为 true，和 0 个故障分开。
HJ 1239 的软件标定识别号、CVN 按原文不足补字符「0」，原样读出；激活信息的公钥是 64 字节二进制，以十六进制给出。
自己解析 GB 17691 帧头用 `new GbFrameDecoder(GbFrame.Header.GB17691)`，构造用 `GbFrame.gb17691(...)`；编码器 `GbFrameEncoder` 两种帧头通用。

### 7. GB/T 28181 视频监控联网（信令）

只做信令，媒体（设备按 RTP 推的 PS 流）交给流媒体服务器（比如 ZLMediaKit）：平台用 `invite` 告诉设备推到哪。SIP 是 Netty 上的文本编解码，不用 JAIN-SIP。

```mermaid
sequenceDiagram
    autonumber
    participant D as 国标设备
    participant P as Gb28181SipServer
    participant Z as 流媒体服务器

    D->>P: REGISTER
    P-->>D: 401（WWW-Authenticate：Digest realm=SIP 域, nonce, algorithm=MD5 / SHA-256）
    D->>P: REGISTER + Authorization
    P-->>D: 200 OK（Date 头给设备校时）
    loop 心跳周期
        D->>P: MESSAGE Keepalive
        P-->>D: 200 OK
    end
    P->>D: MESSAGE Query Catalog
    D->>P: MESSAGE Response Catalog（分包，每包带 SumNum）
    Note over P: 按 SN 汇总，收齐 SumNum 条完成
    P->>D: SUBSCRIBE MobilePosition（Event: presence，到期前自动续订）
    D->>P: NOTIFY MobilePosition
    P->>D: INVITE（SDP：收流地址、端口、y=SSRC）
    D-->>P: 200 OK（SDP）
    P->>D: ACK
    D->>Z: RTP(PS)
    P->>D: MESSAGE DeviceControl（PTZCmd）
    P->>D: BYE
```

```java
Gb28181SipServer server = Gb28181SipServer.builder()
        .serverId("34020000002000000001").domain("3402000000").host("平台对设备可达的地址").port(5060)
        // 查设备密码（可以查库，异步返回）；Credential.reject(...) 拒绝
        .authenticator((deviceId, register, remote) -> CompletableFuture.completedFuture(Credential.password("12345678", "MD5")))
        .listener(new Gb28181Listener() {
            public void onRegistered(SipDevice device, boolean first) { ... }
            public void onCatalog(SipDevice device, Catalog catalog) { ... }
            public void onMobilePosition(SipDevice device, MobilePosition position) { ... }
        })
        .tap((inbound, deviceId, transport, remote, message, wire) -> 原始报文记录)
        .build();
server.start();
server.invite(deviceId, channelId, new InviteRequest(mediaIp, mediaPort, ssrc, MediaTransport.UDP))
        .thenAccept(session -> ...);              // 挂断：server.bye(session.callId())
server.ptz(deviceId, channelId, PtzCmd.move(-1, 1, 0, 128, 0));   // 左上；松开发 PtzCmd.stop()
```

- **传输**：UDP 和 TCP 监听同一个端口，设备用哪种注册，平台就用哪种给它发；UDP 设备按注册时的来源地址发（穿 NAT），TCP 按 Content-Length 拆包。
- **事务**：平台发的请求按 Via 的 branch 匹配应答，UDP 上按 RFC 3261 重传；设备重发的请求（branch 不变）回上次的应答、不重复处理。
- **注册**：摘要认证 MD5 和 SHA-256 都支持，按设备在 Authorization 里声明的算法校验；Expires 为 0 是注销；心跳超时（默认 180 秒）、注册到期、TCP 断开判定离线。
- **MANSCDP**：XML 按声明的字符集解码（GB2312 / GBK 按 GB18030），声明 GB2312 实际发 UTF-8 的也能认；禁用 DTD 防 XXE；没转义的 `&` 自动修正；目录项的全部字段平铺保留。
- **PTZCmd**：8 字节指令（A5H、校验、地址、指令码、速度），方向、变倍、聚焦、光圈、停止、预置位。
- **SDP**：点播 SDP 生成（UDP / TCP 被动 / TCP 主动、y= 行 SSRC），设备应答解析；`SsrcAllocator` 按 SIP 域分配 10 位 SSRC。


### 8. GB/T 19056 行驶记录仪（经 808 传输）

```mermaid
sequenceDiagram
    autonumber
    participant P as 平台
    participant T as 终端
    participant R as 行驶记录仪

    P->>T: 0x8700 行驶记录数据采集命令（命令字 + 19056 下行数据包 AA 75）
    T->>R: 转发采集命令
    R-->>T: 19056 上行数据包（55 7A + 命令字 + 长度 + 数据块 + 校验）
    T->>P: 0x0700 行驶记录数据上传（应答流水号 + 命令字 + 数据块）
    Note over P: 先按 808 校验整帧，再按 19056 校验数据包，Gb19056Blocks 解析数据块<br/>（执行标准版本、驾驶人、实时时间、累计里程、速度记录、事故疑点、超时驾驶……）
    P->>T: 0x8701 行驶记录参数下传（设置类命令）
    T-->>P: 0x0001 通用应答
```


### 9. HJ 212 污染物在线监测

支持 2005、2017、2025 三版，行为以标准原文为准：两版附录 C 的全部报文（2025 版 188 条、2017 版 155 条）都做了解析、组包和逐张对话回放测试，附录 A 的 CRC、SM4 示例逐字节核对。

#### 9.1 上报与应答

```mermaid
sequenceDiagram
    autonumber
    participant D as 数采仪（现场机）
    participant S as Hj212Server
    participant L as 平台（Listener）

    D->>S: TCP 连接（没有登录步骤）
    D->>S: 2011 实时数据（## + 4 位长度 + 数据段 + CRC）
    Note over S: 2025 版先解明文包头，按命令、方向和设备的加密登记决定是否 SM4 解密
    S->>S: 校验 PW，第一条合法数据时上线，记下 PW、ST、版本
    S->>L: onPacket（包上带宽进时记下的异常）
    S-->>D: 9014 数据应答（只看 Flag 的应答位，业务处理成功后回）
    D->>S: 9015 心跳 / 1013 校时请求（2025 版）
    S-->>D: 9013 通知应答
    D->>S: 2061 分包 PNO=1、PNO=2（每包新 QN）
    S-->>D: 每包各回一个 9014
    S->>L: 每包立即交出（默认），带分组信息
```

- **应答只看 Flag 的应答位**，和版本无关（`Hj212Commands.ackFor`）：1001、1013、1014、9015 回 9013；2000~2999、3015、3019、3020 以及 1011、1061、1063、3017、3018 的响应回 9014；9011~9014 和标准外的命令不回。业务层要自己回时用 `Builder.ackPolicy(...)` 替换。
- **解析宽进、异常可查**：附录 C 示例里的毛病（逗号当分号、字段名前后空格、缺分号、`QN=…534,ST=32`、重复字段、省略号……）照样解析，每一处记在 `Hj212Packet.getAnomalies()`；`getItems()` 保留原始顺序和重复项；`ParseOptions.strict()` 严格校验。组包可选 `FormatStyle.ORDERED` 按原顺序原样输出（转发用）。
- **长度上限**：数据段 1024 字节、CP 950 字节（表 2、表 3）。接收容忍到 9999 并记 `OVERSIZE_DATA` / `OVERSIZE_CP`；发出超限默认打日志照发，`Builder.oversizePolicy(REJECT)` 不发。
- **分包**：按 MN + CN + PNUM + DataTime 归组（两版示例每包 QN 都不同），默认逐包交给 Listener，包上 `getSplitGroup()` 可去重；`Builder.splitMode(MERGE)` 收齐再合并。`splitListener` 回调收齐和超时缺包（可用来补采），服务端定时清理超时的组（`splitSweepInterval`，默认 10 秒）。转发到上级平台用 `Hj212Split.split(p, SplitOptions)`：每包新 QN，同时满足 1024 / 950。

#### 9.2 平台下发与回包归属

```mermaid
sequenceDiagram
    autonumber
    participant L as 平台
    participant C as Hj212CommandSender
    participant D as 数采仪（现场机）

    L->>C: send(Hj212Request.of(mn, "2061").param("BeginTime", …).param("EndTime", …))
    C->>D: 2061（QN 严格递增，Flag 要求应答；平台下发的请求不加密）
    alt overTime 秒没收到 9011
        C->>D: 原样重发（QN 不变），最多 reCount 次（默认 10 秒 3 次）
    end
    D-->>C: 9011 请求应答（QnRtn=1，QN 同请求）
    D-->>C: 2061 数据（每条新 QN，DataTime 落在请求时段内）
    C-->>D: 9014（Flag 要求应答时）
    Note over C: 归到请求上，标 requested 后也交给 Listener；每收到一包，执行超时重新计时
    D-->>C: 9012 执行结果（ExeRtn=1，QN 同请求）
    C->>L: Result（QnRtn、ExeRtn、数据）
```

- **回包归属**：9011、9012 和单条参数响应用请求的 QN；历史数据、日志、状态这类回包每条都是新 QN，按"同 MN、同 CN、已回 9011、DataTime 落在请求的 BeginTime~EndTime 内"归属，不带时间段的请求只接受参数、信息类响应。全版本适用。默认 STRICT：时段外的回包不归属，数据照样交给业务，只是不标 requested；`setAttributionPolicy(LENIENT)` 时唯一候选也归属并记异常。注意 2025 版提取用电历史也用 2011（附录 C.39），这期间实时上传的 DataTime 若正好落在时段内，协议层无法区分。
- **执行超时**：从最近一次收到 9011 或回包起算（6.2.2），提取大量历史数据不会传到一半被判失败。
- **重发**：默认按表 1 的 10 秒 3 次；`setRetry(mn, …)` 单台设备设置；下发 1000 成功后自动按设置的值更新这台设备。
- **请求对象** `Hj212Request`：可指定 ST（同一 MN 用不同 ST 上报时，如 2025 C.36~C.40）、QN、是否要求应答、执行超时、加密方式。
- **校时**：现场机发 1013，平台回 9013 后下发 1012；1013 带 PolId 时 1012 带同一个 PolId（设对应仪表的时间），重发时换成当前时间。

#### 9.3 2025 版加密、激活、数据标记、编码字典

- **加密按方向**（6.4.4，`Hj212Crypto.mustEncrypt(cn, direction, version)`）：现场机发的 2000~2999、3020 加密，1014 两个方向都加密（用旧密钥）；平台下发的 2xxx、3020 请求以及 9011~9015 都是明文。CRC 只有 256 种取值，不能凭"明文 CRC 对上"判断明文：解码器先解明文包头，再按 `KeyLookup.mode(mn)` 的登记处理（NONE 只认明文；OPTIONAL 明文 CRC 对上且不像密文才按明文；REQUIRED 只认密文，明文按 `Builder.plaintextPolicy` 丢弃或收下记异常）。下发 1014 的密钥从 `KeyLookup.currentKey(mn)` 取，没有密钥直接失败，不会明文发出新密钥；执行成功后回调 `Hj212KeyEvents`。
- **联网激活**（1001 / 1002，6.8、附录 C.2、C.3）：MN 为空的数采仪不进会话表。1001 自动回 9013，记入待激活表并回调 `Hj212ActivationHandler.onHardwareInfo`；核对硬件指纹后调用 `Hj212CommandSender.activate(硬件序号, 新 MN)`，从原连接下发 1002，现场机用新 MN 回 9011 时按新 MN 上线。没激活就发其他数据默认丢弃（`Builder.unactivatedData(DELIVER)` 可交给业务）。
- **数据标记**（`Hj212Flags`）：按版本和介质给名称、有效性、种类。2017 表 8 沿用原来的有效性约定；2025 表 10 / 11：F 废气叫停运、废水叫停排，不参与统计；T 超量程，废气按量程上限修正后有效、废水无效；B 在 2025 版是闷炉（生产工况）；未标记按附录 G 判定。`selectForStatistics` 按 8.1.1 e）、8.2.1 d）选取参与统计的数据。
- **编码字典**（`Hj212Factors`）：按 2025 版附录 B 全表录入（水、气、声、工况、现场端信息、用电、关键生产工况），2017 版不同的行单独保存；`get(code)` 给 2025 版，`get(code, version)` 按版本；`d205xx` 这类带设备号的编码按实际编码查，`describe("d20105")` 给出说明。2005 版原编码按 ST 分水表、气表转换（`Hj212Versions.toCode2017(code, st)`）。

0.2.0 相对 0.1 的行为变化和恢复旧行为的开关见 [CHANGELOG](CHANGELOG.md)。

### 10. SLP 智能储物柜 + 固件升级

```mermaid
sequenceDiagram
    autonumber
    participant D as 储物柜
    participant S as SlpServer
    participant F as ChunkProvider
    participant L as 平台

    D->>S: 0x01 登录（设备 ID、固件版本、格口数）
    S-->>D: 0x81 登录应答（结果、平台时间、心跳间隔）
    loop 心跳间隔
        D->>S: 0x02 心跳
        S-->>D: 0x82
    end
    D->>S: 0x03 格口状态
    S->>L: onMessage
    S-->>D: 0x83 结果
    L->>S: 0x20 升级通知（版本、大小、CRC32）
    S->>D: 0x20
    D-->>S: 0xA0 应答
    loop 设备要哪片给哪片（断点续传的状态在设备上）
        D->>S: 0x21 分片请求（版本、偏移、长度）
        S->>F: chunk（默认没有固件：回"版本不存在"）
        S-->>D: 0xA1 分片
        S->>L: 升级进度
    end
    D->>S: 0x22 升级结果
    S->>L: onMessage
    S-->>D: 0xA2
```

帧格式：`AA 55 | 版本 | 命令 | 流水号 | 设备 ID 8 | 长度 | 数据 | CRC16`，详见 [PROTOCOL.md](protocol-slp/PROTOCOL.md)。升级分片从 `SlpServer.ChunkProvider` 取，接自己的固件仓库实现这个接口就行。

### 11. 报文解析器（协议中心）

每个协议模块都有一个 `ProtocolInspector`，在 `META-INF/services` 登记。平台的"协议中心"用它解析和构造报文。

```mermaid
flowchart LR
    A["粘贴的十六进制<br/>（空格、换行、0x、抓包偏移列都可以）"] --> B["ProtocolInspectors.parseHex"]
    B --> C["detect：每个解析器打分 0~100"]
    C --> D["选分数最高的（或用户指定的）解析器"]
    D --> E["inspect：切帧、反转义、校验"]
    E --> F["FieldReader 边读边记字节位置"]
    F --> G["字段树：名称、位置、十六进制、解释后的值、问题"]
    H["模板 + 表单输入"] --> I["build：组包、转义、算校验"] --> E
```

## 用这套协议库做的平台

### 车辆智能监控平台（jt-platform）

JT/T 808 全系列车辆监控平台，808、1078、809、主动安全、GB/T 32960、HJ 1239 的接入都用这个协议库。平台本身不开源，设计思路和逐讲教程在[学习站 learn.xiaowuiot.com](https://learn.xiaowuiot.com)，设备接入、协议对接按学习路线系统学；也可以微信扫码加入知识星球「小物学长的物联网实战营」，星球成员绑定后，学习站的星球同步内容免费看：

<p align="center">
  <img src="docs/zsxq-qrcode.jpg" width="360" alt="知识星球「小物学长的物联网实战营」二维码">
</p>

**综合大屏**：车辆分布、实时报警、里程排行、主动安全抓拍

![综合大屏](docs/screenshots/jt-screen.jpg)

**业务场景大屏**：同一套大屏框架，按场景换左右两栏和指标，大屏左上角可以切换

| 环卫收运：点位收运进度、漏收 | 公交：线路模拟图、到站准点率 |
|---|---|
| ![环卫收运大屏](docs/screenshots/jt-screen-waste.jpg) | ![公交大屏](docs/screenshots/jt-screen-bus.jpg) |
| **急救：进行中的任务、各环节用时** | **校车：乘车人数、到站准点（不显示学生姓名）** |
| ![急救大屏](docs/screenshots/jt-screen-ambulance.jpg) | ![校车大屏](docs/screenshots/jt-screen-school-bus.jpg) |

| 实时监控 | 实时视频（1078，多画面） |
|---|---|
| ![实时监控](docs/screenshots/jt-monitor.jpg) | ![实时视频](docs/screenshots/jt-video.jpg) |
| **轨迹回放：超速分段着色、停留点** | **主动安全：ADAS / DSM 报警和附件** |
| ![轨迹回放](docs/screenshots/jt-track.jpg) | ![主动安全](docs/screenshots/jt-adas.jpg) |

### 开源平台

- [vehicle-hub](https://github.com/xiaowu-iot/vehicle-hub)：通用车辆设备平台，JT/T 808 / 1078 / 809、主动安全、GB/T 32960 接入
- [env-hub](https://github.com/xiaowu-iot/env-hub)：HJ 212 环境监测设备平台，2005 / 2017 / 2025 三版混接

## 支持项目

如果 iot-protocols 对你有帮助，欢迎点个 ⭐ Star，或者推荐给身边做物联网协议对接的朋友，这是对项目最大的支持。

遇到问题、有好的想法，欢迎提 Issue，每条都会看。

如果你愿意，也可以请作者喝杯咖啡，所有支持都会用在项目的持续维护上。谢谢！

<p>
  <img src="docs/images/sponsor-card-wechat.png" alt="微信支付" width="240">
  &emsp;&emsp;&emsp;&emsp;&emsp;
  <img src="docs/images/sponsor-card-alipay.png" alt="支付宝" width="240">
</p>

付款时请核对收款方为「小物学长」，收款码以本仓库（GitHub xiaowu-iot/iot-protocols、Gitee 官方仓库）为准，其他地方的复制品与本项目无关。

名单按付款记录显示的昵称列出（已打码）；想换成别的昵称或附上 GitHub 主页，可以提个 Issue、加 QQ 177183719，或在公众号私信告诉我。

### 致谢

| 昵称 | 时间 |
|---|---|
| 🦊\*u | 2026-12 |

[查看全部致谢名单](https://github.com/xiaowu-iot/.github/blob/main/SPONSORS.md)

## 许可证

[Apache License 2.0](LICENSE)

## 联系作者

作者：小物学长

- **QQ**：177183719
- **邮箱**：177183719@qq.com
- 使用问题、功能建议欢迎提 [Issue](https://github.com/xiaowu-iot/iot-protocols/issues)；协议对接的系统讲解见[学习站](https://learn.xiaowuiot.com)
