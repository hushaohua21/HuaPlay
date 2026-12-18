<p align="center">
  <img src="asset/huaplay/HuaPlay.svg" alt="HuaPlay" width="108" />
</p>

<h1 align="center">HuaPlay</h1>

<p align="center">为安卓车机提供本地有线与无线 Apple CarPlay，探索老款领克车机的原生投屏体验。</p>

<p align="center">
  简体中文 · <a href="README.en.md">English</a> · <a href="README.zh-TW.md">繁體中文</a> · <a href="README.ja.md">日本語</a>
</p>

HuaPlay 基于 [DiPlay](https://github.com/shihabal3amri/DiPlay) 与 [xcertplay](https://github.com/shilapi/xcertplay) 开发。应用安装在安卓车机上，通过 USB 或无线网络连接 iPhone，无需额外的 CarPlay 转接盒。项目保留普通版的投屏能力，并为领克 CS11 车机平台开发了独立的 Android 4.4 版本。

**开发状态：** 当前为源码开发与测试阶段。普通版继承 DiPlay 的兼容性成果。CS11 版已完成车机硬件信息采集和多项软件适配，完整的实车 CarPlay 投屏、触控、音频和仪表联动仍待验证。

## 选择适合你的版本

| | HuaPlay 普通版 | HuaPlay CS11 实验版 |
| --- | --- | --- |
| 目标系统 | Android 7.0+（API 24+） | Android 4.4+（API 19+） |
| 主要适配对象 | 比亚迪 DiLink 等兼容安卓车机 | 领克 CS11 车机（Android 4.4） |
| 连接方式 | USB、Wi-Fi Direct、车机热点、同一局域网 | USB 直连、同一局域网、车机热点、Wi-Fi Direct |
| 应用版本 | 0.2.22（继承上游版本号） | 0.9-experimental |
| 构建模块 | `:mobile` | `:cs11`（需 `-Pcs11`） |
| 实车状态 | 兼容性参考上游测试记录 | 实验性，待完整实车验收 |

两版使用独立应用包名，可分别安装。车机固件、USB Host 能力、视频解码器及 iPhone 系统版本都会影响连接效果。普通版的车型实测记录见[兼容性文档](docs/COMPATIBILITY.md)。

## 核心功能

- **CarPlay 投屏** — 连接 iPhone，使用支持 CarPlay 的地图导航、音乐、电话和 Siri，并通过车机触屏操作。
- **无线与有线连接** — 根据车机能力选择 USB 或无线网络连接，支持手机选择、连接状态与故障诊断。
- **画面自定义** — 分辨率、帧率、昼夜模式、安全区域、画面调色及车标自定义。
- **音频与交互** — 媒体和导航音量、音乐缓冲、麦克风及兼容方向盘按键。
- **车辆功能扩展** — 针对特定固件的仪表导航、媒体信息以及可选的车机定位，实际行为取决于车辆接口。
- **本地诊断** — 查看连接、音频和视频状态，主动导出诊断报告用于排查故障。

## 领克 CS11 专项适配

当前参考开发车机来自 2019 款领克 02，经 ADB 确认运行 Android 4.4.3（API 19），采用 ARMv7 架构和 Freescale i.MX6 平台。CS11 其他车型和固件的实际兼容性仍需分别验证。独立模块复用共享的 CarPlay 协议，并为旧系统实现网络、USB、音视频及车机界面适配。

| 功能 | 当前进度 |
| --- | --- |
| 无线连接 | 已实现系统蓝牙、同一局域网、手动热点及实验性自动热点路径，待实车连接验证 |
| USB 连接 | Android 4.4 使用应用内 lwIP 网络栈处理 IPv6 和实验性 USB 直连，已观察到 iPhone USB 枚举，完整会话待验证 |
| 中控投屏 | 默认 1280×720、30 FPS、H.264，可调整画质，支持解码恢复与视频诊断 |
| 音频与电话 | 支持 PCM/Opus 语音、音量调整、麦克风及按键自检，真实通话与回声待测试 |
| 方控与 Siri | 支持标准键码、扫描码学习及语音键绑定，原厂私有方控协议待验证 |
| 仪表与定位 | 实验性转向提示、路名、距离、音乐信息及 Android 定位转发，需逐项核对原车显示 |
| 自动连接 | 可选开机打开、前台连接和断线恢复，需验证车机冷启动及休眠行为 |

后续将重点验证无线连接和音画稳定性、原车界面接管后的恢复，再逐步探索大灯昼夜联动、原车 360 全景影像与隧道辅助定位。

- [CS11 使用与测试指南](docs/CS11.zh-CN.md)
- [CS11 参考车机硬件档案](docs/CS11-DEVICE.zh-CN.md)
- [开发路线图与实车验收清单](docs/CS11-ROADMAP.zh-CN.md)
- [领克车机技术参考](docs/CS11-LYNK-REFERENCE.zh-CN.md)

## 从源码构建

准备 JDK 25、Android SDK Platform 37、Build-Tools 36.0.0 和 Android SDK Platform-Tools。普通版需要 NDK `28.2.13676358`，CS11 版额外需要 NDK `25.2.9519653`。配置 `ANDROID_HOME`，或在本地 `local.properties` 中设置 SDK 路径。

```bash
git clone https://github.com/hushaohua21/HuaPlay.git
cd HuaPlay

# 普通版
./gradlew :mobile:assembleDebug

# CS11 实验版（包含单元测试）
./gradlew -Pcs11 :cs11:testDebugUnitTest :cs11:assembleDebug
```

| 版本 | APK 输出路径 |
| --- | --- |
| 普通版 | `mobile/build/outputs/apk/debug/mobile-debug.apk` |
| CS11 实验版 | `cs11/build/outputs/apk/debug/cs11-debug.apk` |

Windows 下可使用 `gradlew.bat`。CS11 版首次构建会下载并校验 lwIP 2.2.1 源码。

### 本地配件认证

实际连接 iPhone 需要可用的配件认证。源码仓库不包含配件密钥或 Android 签名密钥。若拥有相应凭据的使用授权，可在本地放置以下文件：

```text
asset/offline-mfi/
├── certificate.p7b
└── identity.pk8
```

普通版独立实车测试包使用 `./gradlew :mobile:assembleStandaloneDebug`。CS11 也支持应用内导入本地认证。没有认证文件的源码构建仍可用于界面和相关自检。包含认证文件的 APK 可以被提取私钥，应谨慎保管及使用。详见[构建文档](docs/BUILD.md)和[安全说明](SECURITY.md)。

## 首次使用与问题反馈

1. 将相应 APK 安装到允许安装应用的车机，停车后打开 HuaPlay。开启 iPhone 的 Siri 和 CarPlay。
2. 无线方式先在车机系统中配对 iPhone，按选择的方式准备网络。USB 方式使用支持数据传输的线缆和车机 USB 数据口，并确认授权及信任提示。
3. CS11 用户可先在首页进行音频、按键、网络与 USB 检测，默认使用 1280×720、30 FPS 开始测试。具体步骤见 [CS11 指南](docs/CS11.zh-CN.md)。
4. 遇到故障，在应用中查看并导出诊断报告，检查隐私信息后提交到 [GitHub Issues](https://github.com/hushaohua21/HuaPlay/issues)。请注明车型、车机型号、Android/固件版本、iPhone/iOS、连接方式、复现步骤及故障时间。

更多参考：[普通版安装与连接](docs/INSTALL.md) · [同一局域网](docs/EXISTING_WIFI.md) · [隐私与诊断](docs/PRIVACY.md) · [上游验证记录](docs/VALIDATION.md) · [历史版本变更](CHANGELOG.md)

## 项目结构

| 模块 | 用途 |
| --- | --- |
| `mobile` | 普通版车机应用 |
| `cs11` | Android 4.4 旧车机独立应用与原生 USB 网络实现 |
| `common` | 普通版界面、设置与会话服务 |
| `shared` | 共用 CarPlay 协议、音视频、网络和传输组件 |
| `automotive` / `samples` | 继承的 Android Automotive 应用及示例 |
| `asset/huaplay` | HuaPlay 标识与应用图标资源 |

## 开源许可与致谢

感谢 [DiPlay](https://github.com/shihabal3amri/DiPlay)、[xcertplay](https://github.com/shilapi/xcertplay)、[DiAuto](https://github.com/shihabal3amri/DiAuto) 及相关贡献者为本项目提供协议实现、界面与兼容性基础。项目保留 [GPL-3.0](LICENSE) 许可证，DiAuto 衍生界面适用 [AGPL-3.0](docs/licenses/DiAuto-AGPL-3.0.txt)，其他第三方组件许可见[第三方声明](docs/THIRD_PARTY_NOTICES.md)及 [lwIP 许可](cs11/src/main/assets/licenses/lwip.txt)。

HuaPlay 是独立开源实验项目，未经 Apple CarPlay 认证，与 Apple、领克、吉利或比亚迪无官方关系。CarPlay 及相关商标归其权利人所有。
