<p align="center"><img src="asset/huaplay/HuaPlay.svg" alt="HuaPlay" width="108" /></p>

# HuaPlay

[简体中文](README.md) · [English](README.en.md) · 繁體中文 · [日本語](README.ja.md)

HuaPlay 是基於 [DiPlay](https://github.com/shihabal3amri/DiPlay) 與 [xcertplay](https://github.com/shilapi/xcertplay) 開發的開源 Android 車機應用程式，提供有線及無線 Apple CarPlay，並針對領克 CS11 車機（Android 4.4）開發獨立的實驗版本。

一般版沿用上游的相容性成果。CS11 參考開發車機為 2019 年式領克 02（Android 4.4.3），已完成硬體資訊蒐集及多項軟體適配，完整的實車投影、觸控、音訊與儀表連動仍待驗證。

## 版本選擇

| | HuaPlay 一般版 | HuaPlay CS11 實驗版 |
| --- | --- | --- |
| Android 版本 | 7.0+（API 24+） | 4.4+（API 19+） |
| 主要適配車機 | 比亞迪 DiLink 等相容車機 | 領克 CS11 車機 |
| 版本 | 0.2.22（沿用上游版號） | 0.9-experimental |
| Gradle 模組 | `:mobile` | `:cs11`（使用 `-Pcs11` 啟用） |
| 驗證狀態 | [上游相容性紀錄](docs/COMPATIBILITY.md) | 待完整實車驗證 |

兩版使用不同的應用程式 ID，實際相容性取決於車機韌體、硬體及 iOS 版本。

## 主要功能

- 有線 USB 與無線 CarPlay，支援符合條件的 Wi-Fi Direct、車機熱點及現有 Wi-Fi／同一區域網路。
- 解析度、幀率、日夜模式及畫面調整。
- 音樂、導航提示音、通話、麥克風與相容的方向盤按鍵。
- 依韌體支援的儀表導航及媒體資訊整合。
- 本機連線、音訊及視訊診斷，可手動匯出報告。

CS11 獨立版包含 Android 4.4 的 lwIP USB 直連網路、舊系統音視訊實作、按鍵學習、可選的開機啟動及重新連線、實驗性儀表導航。首次測試可從 1280×720、30 FPS、H.264 開始。

相關簡體中文資料：[CS11 使用與測試指南](docs/CS11.zh-CN.md) · [車機硬體檔案](docs/CS11-DEVICE.zh-CN.md) · [開發路線圖](docs/CS11-ROADMAP.zh-CN.md)。

## 從原始碼建置

安裝 JDK 25、Android SDK Platform 37、Build-Tools 36.0.0、Platform-Tools 及 NDK 28.2.13676358。CS11 另需 NDK 25.2.9519653。設定 `ANDROID_HOME` 或在本機 `local.properties` 中指定 SDK 路徑。

```bash
git clone https://github.com/hushaohua21/HuaPlay.git
cd HuaPlay
./gradlew :mobile:assembleDebug
./gradlew -Pcs11 :cs11:testDebugUnitTest :cs11:assembleDebug
```

| 版本 | APK 產出路徑 |
| --- | --- |
| 一般版 | `mobile/build/outputs/apk/debug/mobile-debug.apk` |
| CS11 | `cs11/build/outputs/apk/debug/cs11-debug.apk` |

實際連線 iPhone 需要可用的配件認證。Git 儲存庫不包含配件及 Android 簽署私密金鑰。取得使用授權後，可在本機 `asset/offline-mfi/` 放置 `certificate.p7b` 及 `identity.pk8`。一般版獨立實車測試包使用 `./gradlew :mobile:assembleStandaloneDebug`，CS11 亦可在應用程式內匯入。APK 內的私密金鑰可被擷取，詳細資訊請參閱[建置說明](docs/BUILD.zh-TW.md)及[安全說明](SECURITY.md)。

## 文件與回報

- [安裝與連線](docs/INSTALL.zh-TW.md)
- [設定與疑難排解](docs/SETTINGS.zh-TW.md)
- [隱私權與診斷](docs/PRIVACY.zh-TW.md)
- [從原始碼建置](docs/BUILD.zh-TW.md)
- [上游驗證紀錄](docs/VALIDATION.md)
- [翻譯維護](docs/LOCALIZATION.zh-TW.md)
- [HuaPlay 問題回報](https://github.com/hushaohua21/HuaPlay/issues)

回報時請提供車型、車機型號、韌體與 Android 版本、iPhone/iOS 版本、連線方式、重現步驟及故障時間。分享診斷報告前請先檢查隱私資訊。

## 開源授權與致謝

感謝 DiPlay、xcertplay、[DiAuto](https://github.com/shihabal3amri/DiAuto) 及所有相關貢獻者。本專案保留 [GPL-3.0](LICENSE) 授權，DiAuto 衍生介面適用 [AGPL-3.0](docs/licenses/DiAuto-AGPL-3.0.txt)，其他元件授權詳見[第三方聲明](docs/THIRD_PARTY_NOTICES.md)及 [lwIP 授權](cs11/src/main/assets/licenses/lwip.txt)。

HuaPlay 為獨立開源實驗專案，未經 Apple CarPlay 認證，與 Apple、領克、吉利或比亞迪無官方關係。CarPlay 及相關商標歸各權利人所有。
