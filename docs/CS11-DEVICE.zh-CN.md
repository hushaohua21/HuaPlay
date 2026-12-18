# 领克 02 CS11 车机开发档案

2026-12-16 通过 USB ADB 只读采集。车型按项目记录为 2019 款领克 02。以下数据对应 **CS11 · cs11_19a_h · 固件 19.01.12.04961.00000**，与 Android 11 的 CS11_A4 分开记录。采集时 HuaPlay 在前台，iPhone 已接入 USB。未改动车机设置，未发起投屏或向仪表发送指令。

开发时先按 **API 19、armeabi-v7a、1280×650 可用窗口** 复现。视频先试 1280×720、30 帧、H.264。有线连接已观察到 USB 枚举，仍需验证 NCM 收发和隧道建立。后续按[实车验收清单](CS11-ROADMAP.zh-CN.md)记录首帧、触控和音频结果。

## 系统与构建

| 项目 | 实机读数 |
| --- | --- |
| 厂商 / 型号 / 产品 | Freescale / CS11 / `cs11_19a_h` |
| 系统 | Android 4.4.3，API 19，`user`，编译日期 2020-12-05 |
| 固件属性 | `ro.build.system.version=19.01.12.04961.00000`，`ro.build.systema.version=18.00.11.84241.00000` |
| 内核与板卡 | Linux 3.10.53+，`armv7l`，`imx6` / `SABREAUTO` |
| CPU | Freescale i.MX6 Quad/DualLite，4 个 ARMv7 核，支持 NEON，CPU0 报告最高 996 MHz |
| ABI | 主 ABI `armeabi-v7a`，兼容 `armeabi` |
| 内存与存储 | `MemTotal=1649680 kB`，`SwapTotal=0 kB`，`/data` 总计 36.2G，采集时可用 35.5G |
| Dalvik | `heapgrowthlimit=64m`，`heapsize=384m`。普通应用按 64 MiB 预算，避免缓存多帧全尺寸位图 |
| 已安装应用 | `com.shihab.diplay.cs11`，`0.6-experimental`，versionCode 6，targetSdk 37，debuggable |

对应模块为 [cs11](../cs11/build.gradle)，[构建步骤](CS11.zh-CN.md#从源码构建)使用 `-Pcs11`。车机运行 ARMv7 版本，模拟器上的 x86 测试不能覆盖该机的原生库和硬件解码路径。

## 屏幕、触控与视频

| 层级 | 实测值 | 取值依据 |
| --- | --- | --- |
| 内置显示 | 1920×1080，约 60 Hz，横屏，旋转 0 | `wm size` 物理尺寸、`dumpsys display` |
| 系统逻辑屏幕 | 1280×720，160 dpi（mdpi） | `wm size` 覆盖值、`wm density` |
| HuaPlay 前台窗口 | 左上 (0, 0)，右下 (1280, 650)，底部相差 70 px | `Cs11Activity` 的 `mFrame` 与窗口策略的 `mStable`、`mContent` 一致 |
| 触摸屏 | `SYNAPTICSTOUCH`，原始 X 0–1920、Y 0–1080，输入系统映射到 1280×720 | `dumpsys input` |
| GPU | Vivante GC2000，OpenGL ES 3.0，驱动 `V5.0.11.p8.41671` | `dumpsys SurfaceFlinger` |

布局和触控换算以运行时 View 尺寸与视频实际绘制区域为准。Android 已对原始触点做过映射。投屏时复核系统栏变化、四角触点和留边，避免重复缩放或固定扣除 70 px。

`/system/etc/media_codecs.xml` 列出硬解 `OMX.Freescale.std.video_decoder.avc.v3.hw-based`（`requires-allocate-on-output-ports`）和软解 `OMX.google.h264.decoder`，未见 HEVC。还需用实际视频确认选中的解码器、首帧及持续帧率。

## USB 与无线连接

采集时车机对电脑的 USB 功能为 `mtp,adb`。另一条 USB Host 链路上，内核在 `/sys/bus/usb/devices/2-1.4` 枚举到 Apple `05ac:12a8`，速率 480 Mb/s，共 6 个配置，当前配置 6。下表来自该次连接的 USB 描述符，路径、接口号和端点可能随设备或配置变化。

| 接口 | 类 / 子类 / 协议（十六进制） | 用途与端点 |
| --- | --- | --- |
| 0 | `06/01/01` | 图像传输，OUT `02`，IN `81`，中断 IN `83` |
| 1 | `ff/fe/02` | USBMUX，OUT `04`，IN `85` |
| 2 | `ff/fd/01` | Apple Ethernet，备用设置 1、2 均为 OUT `05`，IN `86` |
| 3 → 4 | `02/0d/00` → `0a/00/01` | 第一组 NCM，控制中断 IN `87`，数据备用设置 1 为 OUT `06`，IN `88` |
| 5 → 6 | `02/0d/00` → `0a/00/01` | 第二组 NCM，控制无中断端点，数据备用设置 1 为 OUT `07`，IN `89` |

- 采集时接口 2、4、6 都在备用设置 0，均无活动端点。两条 CDC Union 描述符分别关联 3→4、5→6。回归 [KitKatUsb](../cs11/src/main/java/com/shilapi/xcertplay/transport/KitKatUsb.kt) 和 [NcmFunctionDiscovery](../shared/src/main/java/com/shilapi/xcertplay/transport/NcmFunctionDiscovery.kt) 时，检查控制与数据接口配对、切换备用设置及双向收发。
- 未找到 `/dev/tun`、`/dev/net/tun`、`/sys/class/misc/tun`，`/proc/misc` 未列出 tun，包管理器未找到 `com.android.vpndialogs`。依赖 Android VPN 的有线路径需单独验证授权和隧道建立。USB 枚举成功只覆盖前一步。
- 系统声明 USB Host/Accessory、蓝牙、BLE、Wi-Fi、Wi-Fi Direct。采集时系统蓝牙开关值为 1，Wi-Fi 关闭。尚未核实 Android 配对列表、iAP2、热点、直连建组或无线投屏。
- 未找到 `com.android.documentsui`，包管理器的 Intent 列表也未见 `OPEN_DOCUMENT`、`CREATE_DOCUMENT` 或 `GET_CONTENT`。实测认证导入、车标选择和备份恢复时需检查是否有可用选择器。

## 声音、按键与定位

- **音频**　`/system/etc/audio_policy.conf` 的主输出为扬声器、PCM 16 位立体声，内置麦克风支持 PCM 16 位单声道和立体声。两者均列出 8、11.025、16、22.05、24、32、44.1、48 kHz。AudioFlinger 有多条 48 kHz 和 32 kHz 输出线程。声卡名包含 `imx-ssi1-bt`、`imx-ssi2-entertainment`、`imx-ssi3-tts-phone`。具体音频流路由、焦点、回声和通话需实测。
- **按键**　`rpc_keys.33` 使用 `/system/usr/keylayout/Generic.kl`。文件中扫描码 163、164、165 分别映射到下一曲、播放暂停、上一曲，217 为搜索，226 为耳机键。方向盘实际发出的扫描码和应用能收到的事件仍需在自检页逐键记录。
- **光感**　系统声明 `android.hardware.sensor.light`，但 `dumpsys sensorservice` 仅列出 ICM20600 加速度计和陀螺仪两种硬件传感器。启用自动昼夜前检查光感实例和实际回调。
- **定位**　`pm list features` 未列出 GPS，`dumpsys location` 中出现 `gps`，采集时 Enabled Providers 列出 `passive`、`fused`。是否能向应用提供新鲜、有效的坐标仍待验证。

## 亿咖通接口

`BOOTCLASSPATH` 包含 `/system/framework/ecarx.adapterapi.jar`。从同名 odex 的方法表核对到以下签名，包前缀为 `com.ecarx.xui.adaptapi.diminteraction`。本次仅核对静态接口，未验证第三方应用权限、调用效果或仪表显示。

| 接口 | 固件中的方法 |
| --- | --- |
| `DimInteraction` | `create(Context)`、`getNaviInteraction()`、`getMediaInteraction()` |
| `INaviInteraction` 路线 | `notifyTurnByTurnStarted()`、`notifyTurnByTurnStopped()`、`updateNextGuidancePointName(String)`、`updateDistanceToNextGuidancePoint(int)`、`updateDistanceToDestination(int)`、`updateETA(int)`、`updateDriveDirection(int)` |
| `INaviInteraction` 图标与到达 | `updateTurnByTurnArrow(int)` 和 `(Bitmap)` 两种重载，`notifyDestinationReached(String, int)` 和 `(String, Bitmap)` 两种重载 |
| `IMediaInteraction` | `updatePlaybackInfo(IPlaybackInfo)`、`updateCurrentProgress(long)`、`updateCurrentSourceType(int)`、`updateMediaSourceTypeList(int[])`、`updatePlaylist(int, List)`、`setMediaInteractionCallback(IMediaInteractionCallback)` |

[ClusterLink.kt](../cs11/src/main/java/com/shilapi/xcertplay/cs11/ClusterLink.kt) 的 0.6 实现使用整数箭头和 Android 媒体服务。后续可单独验证位图箭头和仪表媒体接口。方法表中未见导航颜色设置方法。

| 适配方向 | `service list` 中的服务或已安装包 |
| --- | --- |
| 仪表、导航 | `com.ecarx.dim_interaction` 0.0.32，`ecarx.naviservice` 1.0.36-L-20190102.3890，`ecarx.autonavidrservice` 4.4.3-20171106，`com.autonavi.amapauto` 2.7.8.24546 |
| 按键、语音 | `ecarx_hardkey_service`、`EcarxInputDispatcherService`、`ecarx_voice_service`、`ecarx_vr_service` |
| 音频、蓝牙 | `ecarx_audio`、`ecarx_bluetooth_service`、`ecarx_btuiservice`、`bluetooth_manager` |
| 车辆信号、影像 | `carsignal`、`cmaplatform`、`avm_service`、`video_source_manager_service`。尚未确认本车 360 硬件及可用信号 |

## 固件升级后复核

电脑仅连接目标车机时可执行以下只读命令。记录新日期、固件号和变化项，保留旧版本结果。不要提交完整系统转储、序列号、网络地址、配对信息或位置记录。

```sh
adb shell getprop ro.product.device
adb shell getprop ro.build.system.version
adb shell getprop ro.build.version.sdk
adb shell wm size
adb shell wm density
adb shell dumpsys window policy | grep -E 'mStable=|mContent='
adb shell dumpsys window windows | grep -A 30 'Window #[0-9].*cs11.Cs11Activity}' | grep 'mFrame='
adb shell cat /system/etc/media_codecs.xml | grep -E 'video_decoder.avc|video/avc|video/hevc'
adb shell service list | grep -Ei 'ecarx|carsignal|cmaplatform|avm_service'
adb shell ls -l /dev/tun /dev/net/tun /sys/class/misc/tun
adb shell pm path com.android.vpndialogs
adb shell pm path com.android.documentsui
```
