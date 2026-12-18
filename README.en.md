<p align="center"><img src="asset/huaplay/HuaPlay.svg" alt="HuaPlay" width="108" /></p>

# HuaPlay

[简体中文](README.md) · English · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

HuaPlay is an open-source Android head-unit receiver for wired and wireless Apple CarPlay, based on [DiPlay](https://github.com/shihabal3amri/DiPlay) and [xcertplay](https://github.com/shilapi/xcertplay). It also includes an independent legacy edition targeting Lynk & Co CS11 head units running Android 4.4.

The main edition inherits upstream compatibility work. The CS11 edition is experimental. A reference CS11 head unit from a 2019 Lynk & Co 02 running Android 4.4.3 has been inspected over ADB, but a complete vehicle CarPlay session, including video, touch, audio and cluster guidance, remains to be validated.

## Editions

| | HuaPlay | HuaPlay CS11 |
| --- | --- | --- |
| Android | 7.0+ (API 24+) | 4.4+ (API 19+) |
| Target | Compatible Android head units, including BYD DiLink | Lynk & Co CS11 head units |
| Version | 0.2.22 (upstream baseline) | 0.9-experimental |
| Gradle module | `:mobile` | `:cs11` (enable with `-Pcs11`) |
| Validation | [Upstream compatibility records](docs/COMPATIBILITY.md) | Pending complete vehicle testing |

The editions use distinct Android application IDs. Compatibility depends on head-unit firmware, hardware and iOS version.

## Features

- USB and wireless CarPlay using compatible Wi-Fi Direct, car hotspot or existing Wi-Fi networks.
- Configurable resolution, frame rate, day/night appearance and display settings.
- Media, navigation prompts, microphone, calls and compatible steering-wheel controls.
- Firmware-dependent instrument cluster navigation and media integration.
- Local connection and media diagnostics with user-initiated export.

The CS11 module includes Android 4.4 USB direct networking through lwIP, a legacy audio/video implementation, configurable steering-wheel key learning, optional startup and reconnection, and experimental cluster guidance. Start testing at 1280×720, 30 FPS, H.264. The implementation and troubleshooting instructions are in [the CS11 guide (Chinese)](docs/CS11.zh-CN.md). The [device profile](docs/CS11-DEVICE.zh-CN.md) and [roadmap](docs/CS11-ROADMAP.zh-CN.md) are also available in Chinese.

## Build from source

Use JDK 25, Android SDK Platform 37, Build-Tools 36.0.0, Platform-Tools and NDK 28.2.13676358. The CS11 module additionally requires NDK 25.2.9519653. Configure `ANDROID_HOME` or a local `sdk.dir` value.

```bash
git clone https://github.com/hushaohua21/HuaPlay.git
cd HuaPlay
./gradlew :mobile:assembleDebug
./gradlew -Pcs11 :cs11:testDebugUnitTest :cs11:assembleDebug
```

| Edition | APK |
| --- | --- |
| Main | `mobile/build/outputs/apk/debug/mobile-debug.apk` |
| CS11 | `cs11/build/outputs/apk/debug/cs11-debug.apk` |

A real iPhone connection requires working accessory authentication. The Git repository excludes credential and signing keys. If authorized to use the corresponding credentials, configure `asset/offline-mfi/certificate.p7b` and `asset/offline-mfi/identity.pk8` locally. The main standalone test package is built with `./gradlew :mobile:assembleStandaloneDebug`; the CS11 edition also supports local credential import. A bundled private key can be extracted from an APK. See [build instructions](docs/BUILD.md) and [security notes](SECURITY.md).

## Documentation and feedback

- [Installation and connection](docs/INSTALL.md)
- [Compatibility and troubleshooting](docs/COMPATIBILITY.md)
- [Existing Wi-Fi / Same LAN](docs/EXISTING_WIFI.md)
- [Privacy and diagnostics](docs/PRIVACY.md)
- [Upstream validation](docs/VALIDATION.md) and [release history](CHANGELOG.md)
- [HuaPlay issues](https://github.com/hushaohua21/HuaPlay/issues)

When reporting a problem, include the car and head-unit model, firmware and Android version, iPhone and iOS version, connection mode, reproduction steps and failure time. Review exported reports before sharing them.

## Credits and license

HuaPlay builds on DiPlay, xcertplay and [DiAuto](https://github.com/shihabal3amri/DiAuto). The project retains [GPL-3.0](LICENSE), the DiAuto-derived UI is covered by [AGPL-3.0](docs/licenses/DiAuto-AGPL-3.0.txt), and other components have their own [license notices](docs/THIRD_PARTY_NOTICES.md), including [lwIP](cs11/src/main/assets/licenses/lwip.txt).

HuaPlay is an independent experimental project and is not Apple CarPlay certified. It has no official affiliation with Apple, Lynk & Co, Geely or BYD. CarPlay and associated trademarks belong to their respective owners.
