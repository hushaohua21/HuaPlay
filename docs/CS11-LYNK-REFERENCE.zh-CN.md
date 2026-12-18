# 领克 CS11 的 DiPlay 旧版对照分析

2026-12-17，适用于[本车 Android 4.4.3、Freescale i.MX6、ARMv7](CS11-DEVICE.zh-CN.md)。对照版本为车主确认有线、无线均可投屏的 `0.2.7-lynk-api19-82`，以及本地 HuaPlay CS11 0.7 实验版。下文另列 0.8 和 0.9 的改动及待验证项。

## 样本与证据

- 上次在车机上见到旧包 `com.shihab.diplay.legacy`。[上游 0.2.7 构建配置](https://github.com/shihabal3amri/DiPlay/blob/cd5f8bde074e167c09dc1d45219838fa0b5d39c6/mobile/build.gradle.kts#L17-L21) 的包名和最低 SDK 分别为 `com.shihab.diplay` 和 28。只凭前缀无法判断领克版的实现。
- [早期无线记录](https://github.com/Jones119/LKplay/blob/48ed1066902c7d48e350a2429da9a2b56c409b54/docs/_digest/24-EasyPlay%E9%A2%86%E5%85%8B%E7%89%88%E9%80%86%E5%90%91%E4%B8%8E%E5%AE%89%E5%85%A8%E8%AF%84%E4%BC%B0.md)、[第 71 版对照](https://github.com/Jones119/LKplay/blob/48ed1066902c7d48e350a2429da9a2b56c409b54/docs/_digest/42-EasyPlay-v71-%E9%80%86%E5%90%91%E4%B8%8E%E5%8F%AF%E7%A7%BB%E6%A4%8D%E5%80%99%E9%80%89.md)、[第 74 版有线记录](https://github.com/Jones119/LKplay/blob/48ed1066902c7d48e350a2429da9a2b56c409b54/docs/_digest/57-EasyPlay%E6%9C%89%E7%BA%BF%E6%B5%81%E7%95%85%E5%BA%A6%E9%80%86%E5%90%91%E5%AF%B9%E6%AF%94%EF%BC%882026-10-12%EF%BC%89.md) 将相同包名和版本格式对应到 EasyPlay 领克系列。这些是另一位开发者对相邻版本的分析。下文优先依据第 82 版 APK，旧记录仅用于对照。
- [LKplay](https://github.com/Jones119/LKplay) 是另一个 CS11 项目。下文单列它的实车经验，避免将其修复直接归给第 82 版。

## 第 82 版 APK 静态分析

本次由车主提供 `EasyPlay-Lynk-Android4.4-10-82.apk`，本机只读分析，未运行或安装。文件 SHA-256 为 `82c93aa5f275090a4c002366f68de0bd0b40a7971083502e3e38ab8767d0c871`。包名 `com.shihab.diplay.legacy`，versionCode 82，versionName `0.2.7-lynk-api19-82`。最低 API 19，目标 API 28，ARMv7。v1、v2 签名校验通过，未与车机上的签名比对。检查了四个 DEX 和 ARMv7 库，未复用其二进制和认证材料。

### 橙色仪表箭头

车主观察到橙色。第 82 版的 `LegacyLynkNavigationBridge` 通过亿咖通 `DiServer` 取得 `INavigationDI`，支持直接取得导航接口和经 `IAdapterDI.getINavigationDI()` 取得。其 `TurnSender` 调用 `turnByTurn(Turn)`，以整数 `setArrow2` 选择图标，附带路名、到路口距离、剩余距离和秒数。显示和结束的状态分别为 1 和 3。此路径没有传递 Bitmap、颜色值或着色指令，颜色很可能由仪表固件决定。

| 转向示例 | 第 82 版 Turn 编号 | HuaPlay 原适配器编号 |
| --- | ---: | ---: |
| 左转 | 7 | 102 |
| 右转 | 6 | 103 |
| 直行 | 1 | 109 |
| 掉头（右行 / 左行） | 2 / 3 | 108 |
| 进入环岛 | 15 | 111 |
| 环岛指定出口 | 29 | 111，文字带出口编号 |
| 目的地 | 17 | 115 |

HuaPlay 的 [Cs11TurnService](../cs11/src/main/java/com/shilapi/xcertplay/cs11/Cs11TurnService.kt) 在既有 CS11 仪表导航开关下使用同一服务协议。接口缺失、转向编号有歧义或剩余量不完整时，沿用 [DimOutput](../cs11/src/main/java/com/shilapi/xcertplay/cs11/ClusterLink.kt)。两套编号独立。第 82 版将动作 19 与进环岛归为同一编号，项目原有映射为掉头，未在新接口中猜测方向。未知动作仍隐藏。车机实测前不能保证颜色、位置和指向。

### 连接与媒体

| 领域 | 第 82 版可定位的实现 | 对 HuaPlay 的意义 |
| --- | --- | --- |
| 有线配对 | `LockdownTlsEngineFactory.create` 在 API 21 以下选用内置 Bouncy Castle JSSE，且只启用 TLS 1.2。较新系统才同时考虑 1.3 | 先用现有 Conscrypt 做实机配对。若仍失败，单独对比 TLS 1.2、客户端证书选择和握手阶段 |
| USB 设备 | `LegacyUsbConfiguration.find/ncm` 优先带 Apple Ethernet 的配置，校验 CDC Union、控制接口、空闲备用设置、数据端点和功能描述符 | 本车有两组 NCM。按 Union 关联控制和数据接口，避免依赖枚举顺序 |
| NCM | `NcmUsbBridge.openLegacyWithApi` 和 `NcmNegotiation` 先切空闲备用设置，读取参数，按能力设置 NTB16、CRC 和输入长度，再启用数据接口及包过滤。旧版传输上限 16384 字节 | 对比每步成功状态，检查实际输入输出长度、对齐和首包，不固定手机接口编号 |
| USB 网络 | `LwipSessionNetwork` 从 NCM 取 MAC，启动 `libdiplay_lwip.so`，读取网络栈返回的 IPv6 地址。ARMv7 的 `dp_start` 调用 `netif_create_ip6_linklocal_address` 并加入 `ff02::fb` | 该路径使用动态链路地址。入组本身不能证明每次连接必须完成 mDNS 问答。需实测手机查询和 TCP 连接顺序 |
| 无线 | `LegacyHotspotController` 读原车热点配置并有启用热点的路径。蓝牙 iAP2 交接，`CarPlayBonjour` 使用 JmDNS，`bindCarPlayDiscoveryFamilies` 支持单地址族回退 | 保持首次端口占用和第二次绑定冲突的诊断分离。先测现有手动热点 |
| 视频 | `LegacyVideoDecoder` 配合 `LegacyVideoBacklogRecovery` 和 `LegacyVideoSoftRecovery` 跟踪积压、关键帧、输出和恢复超时 | 分开记录收到视频、解码输出、纹理刷新。只有持续输入却无输出时才考虑恢复 |
| 音频 | `LegacyAudioRenderer` 管理解码和 AudioTrack 缓冲，含 Opus 原生库。`LegacyMicrophoneSources.candidates` 对 API 19、Freescale、CS11 的自动模式选择 MIC | HuaPlay 先试 VOICE_COMMUNICATION。若录音启动成功但语音无声，优先对比 MIC 的有效采样和回声情况 |
| 方控 | `LegacyWheelLearningDialog`、`LegacyWheelMappings` 支持学习映射。`LegacyWheelDispatcher` 有 150 毫秒跨来源去重窗口 | 记录物理键和媒体广播是否重复触发，确认后再选择窗口 |
| 重连 | `WiredStartWatchdog` 分开处理启动、再次请求与会话激活，`FirstTcpWatchdog` 关注首次接入。`LegacySessionService` 有无线准备重试与启动超时 | 以最后成功阶段定位失败，避免在会话已激活时重复初始化 USB |

第 82 版和 HuaPlay 的 USB Lockdown 专用信任管理器都未执行通用 X.509 证书链校验。手机信任提示、配对记录和 TLS 协议协商要分开验证。

## HuaPlay 0.8 的改动

0.7 已接入仪表转向服务。0.8 沿用原车绘制方式，未提取旧包图标、原生库或认证材料。以下改动已做本地测试，实车仍需核对。

| 路径 | 本地实现 | 实车验收重点 |
| --- | --- | --- |
| 配对 | KitKat 私有 Conscrypt 在进入握手时保持 TLS 1.2，保留现有配对记录格式 | 解锁、信任、握手完成并进入 NCM |
| USB | [KitKatNcm](../cs11/src/main/java/com/shilapi/xcertplay/transport/KitKatNcm.kt) 按通知端点和 CDC Union 选接口。先切空闲设置，协商参数后切数据接口。NTB16 按设备返回值对齐，传输不超过 16 KiB | 两组接口的选择、控制请求、首个双向数据包 |
| IPv6 | 从实际采用的 MAC 派生 EUI-64，给 iAP2 和本地 lwIP 使用相同地址。加入 `ff02::fb`，在 USB 上发送 [AirPlay 服务通告并应答查询](../cs11/src/main/java/com/shilapi/xcertplay/network/UsbDiscovery.kt) | iPhone 的邻居请求、查询、首个 TCP 和 RTSP 会话 |
| 无线与重连 | 可选读取并启用车机已有热点。前台插线和已激活会话意外断线可选重试。两项默认关闭 | 蓝牙交接、热点权限、断开后热点状态、UDP 5353 首次绑定。USB 独立应答不处理无线端口占用 |
| 视频与音频 | [VideoRecovery](../cs11/src/main/java/com/shilapi/xcertplay/cs11/VideoRecovery.kt) 在持续输入且显示停滞时限次重建。CS11 API 19 优先 MIC，保留语音通信回退 | 前后台切换、真实首帧、长时间画面、Siri 拾音和回声 |
| 方控与音乐 | 在已有按键学习上增加 150 毫秒跨来源去重。匹配当前歌曲的封面后提交给 Android 媒体服务 | 轻按、长按、切歌、通话、原车是否读取封面 |

0.8 没有照搬旧版的 TLS 提供程序、完整的视频积压策略或无线启动重试流程。

## HuaPlay 0.9 的改动

- KitKat USBMUX 在同一超时预算内分段发送。仅在系统确认写入部分字节时从剩余位置继续，不重放已经确认的数据。
- 无线首次绑定失败限次重试，次要地址绑定失败保留已有服务。等待热点关闭、启动超时、用户授权和断线重试分别处理。
- 视频接收和解码分开，积压时有界丢弃并重新等待关键帧。音乐按实际播放进度和连续迟到情况调整缓冲。麦克风静音按样本时长计算。
- [诊断标记与实车排查指南](CS11.zh-CN.md#09-连接与音视频诊断)列出判定条件。已通过本地模拟测试，实车上的解码时延、声音、热点权限与休眠行为仍待核对。

下面两节保留 0.7 的调研基线，便于回查原有差异。

## 0.7 有线调研记录

本车上次已到 USBMUX 和 Lockdown 配对，最后一个明确错误是系统 TLS 引擎缺少 1.2 和 1.3。0.7 在 [KitKatUsb.kt](../cs11/src/main/java/com/shilapi/xcertplay/transport/KitKatUsb.kt) 引入独立 Conscrypt，需先验证手机信任、TLS 完成和 CarKit 控制通道打开。下列差异会影响后面的网络通信，无法解释之前的 TLS 报错。

1. **USB 接口配对与协商。** [第 74 版记录](https://github.com/Jones119/LKplay/blob/48ed1066902c7d48e350a2429da9a2b56c409b54/docs/_digest/57-EasyPlay%E6%9C%89%E7%BA%BF%E6%B5%81%E7%95%85%E5%BA%A6%E9%80%86%E5%90%91%E5%AF%B9%E6%AF%94%EF%BC%882026-10-12%EF%BC%89.md) 描述了原始 USB、NCM 和进程内 lwIP。该版本在数据接口备用设置 0 协商参数，再切到备用设置 1。本车配置 6 有两组 NCM，分别为 3→4 和 5→6。HuaPlay 已优先选择带 Apple Ethernet 的配置，但 [NcmFunctionDiscovery](../shared/src/main/java/com/shilapi/xcertplay/transport/NcmFunctionDiscovery.kt) 分别取控制和数据接口，[NcmUsbBridge.open](../shared/src/main/java/com/shilapi/xcertplay/transport/NcmUsbBridge.kt) 直接切换备用设置。建议按 CDC Union 确定配对，并用重排两组接口的描述符测试。记录协商能力、块大小和首个双向数据包，按手机返回值选择参数，避免固定接口号。
2. **USB IPv6 地址。** [LKplay 同机对照](https://github.com/Jones119/LKplay/commit/c2d3a5de66cc457c112cf6f0de6deca70f541fc3) 观察到参考应用用链路 MAC 推导 EUI-64 地址。HuaPlay [默认地址](../shared/src/main/java/com/shilapi/xcertplay/orchestration/CarPlayRuntimeConfig.kt) 是 `fe80::2`，[控制器](../shared/src/main/java/com/shilapi/xcertplay/orchestration/CarPlayController.kt) 同时将它交给协议栈和 iAP2。建议以同一条 NCM 链路实际选定的 MAC 派生地址做对照，核对 iAP2 通告、邻居应答、监听地址和手机发起 TCP 连接的目标。固定地址是否影响本机仍需验证。
3. **USB 上的服务发现。** [LKplay 有线实测](https://github.com/Jones119/LKplay/blob/48ed1066902c7d48e350a2429da9a2b56c409b54/docs/_digest/65-%E6%9C%89%E7%BA%BFCarPlay%E7%94%A8%E6%88%B7%E6%80%81%E6%A1%A5%E4%B8%8A%E7%BA%BF%E6%88%90%E5%8A%9F%EF%BC%88%E6%97%A0root%E6%97%A0adb%EF%BC%89.md) 及其 [mDNS 应答实现](https://github.com/Jones119/LKplay/commit/2d2bccb69c8c7943a14a8f8fd87210222f8fade4) 记录了 IPv6 组播的作用。HuaPlay 的 [DirectUsb](../cs11/src/main/java/com/shilapi/xcertplay/network/DirectUsb.kt) 能手工回应邻居请求，但普通输出要等学到对端单播 MAC。[lwIP 配置](../cs11/src/main/jni/lwipopts.h) 关闭 MLD，当前 USB 路径没有独立的 mDNS 应答器。先统计手机发出的邻居请求、发往 `ff02::fb` 的查询、TCP SYN 与 RTSP SETUP。若有查询但无连接，优先补齐 USB 链路内的组播收发和服务应答。系统 Wi-Fi 上的 JmDNS 无法代替该功能。

## 0.7 无线和首帧调研记录

- **无线。** [早期领克版](https://github.com/Jones119/LKplay/blob/48ed1066902c7d48e350a2429da9a2b56c409b54/docs/_digest/24-EasyPlay%E9%A2%86%E5%85%8B%E7%89%88%E9%80%86%E5%90%91%E4%B8%8E%E5%AE%89%E5%85%A8%E8%AF%84%E4%BC%B0.md) 读取并沿用车机热点配置，通过蓝牙 iAP2 交接 Wi-Fi 信息，手机入网后通过 Bonjour 发现 AirPlay。HuaPlay 支持手动车机热点。先核对热点名称、地址和手机入网状态，之后再考虑固件允许的热点自动化。不要在日志保存密码。
- **UDP 5353。** [第 71 版记录](https://github.com/Jones119/LKplay/blob/48ed1066902c7d48e350a2429da9a2b56c409b54/docs/_digest/42-EasyPlay-v71-%E9%80%86%E5%90%91%E4%B8%8E%E5%8F%AF%E7%A7%BB%E6%A4%8D%E5%80%99%E9%80%89.md) 和 [LKplay 修复](https://github.com/Jones119/LKplay/commit/6902164ac06be6334acb06c5aa6e947090e31743) 都提到双栈自冲突。即使旧版已经停止，第二次绑定也可能失败。[CarPlayBonjour](../shared/src/main/java/com/shilapi/xcertplay/network/CarPlayBonjour.kt) 在 KitKat 已保留首次成功的注册。要分别核对首个绑定、第二地址降级及手机实际发现。首次绑定失败仍应报错。
- **画面。** 第 74 版有线记录提到 Freescale H.264 硬解和 TextureView。[KitKatMedia](../cs11/src/main/java/com/shilapi/xcertplay/cs11/KitKatMedia.kt) 已统计解码器输出，[Cs11Activity](../cs11/src/main/java/com/shilapi/xcertplay/cs11/Cs11Activity.kt) 尚未利用纹理更新回调。优先区分视频到达、解码器输出和新纹理可见三个时间点。参考 [CS11 黑屏恢复](https://github.com/Jones119/LKplay/commit/a14dedb77c5d5bf0fd61f6a1868dc875094ee889)，持续有输入却没有画面更新时才考虑限次重建解码器。静态地图低帧率不应单独触发重建。

## 下次实车如何验证

停车后先比对已装旧包与样本的版本和签名，再记录连接阶段。保留原应用、授权和配对数据，不复制认证材料。用同一部手机、同一接口和同一根数据线分开运行两款应用。

| 场景 | 观察结果 |
| --- | --- |
| 仪表 | 在真实路线中核对左右转、掉头、环岛、结束清除及颜色。用 `adb -d logcat -s HuaPlayDIM:I` 区分服务与原适配器。模拟接口测试无法验证固件绘制 |
| USB 冷启动与拔插 | 配对完成、CarKit 打开、NCM 双向流量、iAP2 宣告、手机 TCP 连接、SETUP 成功、可见首帧 |
| 无线冷启动与重连 | 蓝牙交接、热点入网、5353 注册、手机发现、首帧、声音切换 |
| 返回前台与音频 | 新纹理出现、四角触控、音乐和导航混音、Siri 收音、回到音乐 |

若旧版只在 Wi-Fi 同时可用时通过 USB 启动，需查看实际媒体流量经过 NCM 还是热点，再确定两款应用的差异。
