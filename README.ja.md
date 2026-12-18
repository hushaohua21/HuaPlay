<p align="center"><img src="asset/huaplay/HuaPlay.svg" alt="HuaPlay" width="108" /></p>

# HuaPlay

[简体中文](README.md) · [English](README.en.md) · [繁體中文](README.zh-TW.md) · 日本語

HuaPlay は [DiPlay](https://github.com/shihabal3amri/DiPlay) と [xcertplay](https://github.com/shilapi/xcertplay) を基に開発された、Android 車載端末向けの有線・無線 Apple CarPlay レシーバーです。Lynk & Co の CS11 車載端末（Android 4.4）向けに、独立した実験版も開発しています。

通常版は上流プロジェクトの互換性対応を継承しています。CS11 の開発では 2019 年式 Lynk & Co 02（Android 4.4.3）を参考端末として ADB による実機情報の取得とソフトウェアの対応を進めていますが、実車での CarPlay 映像、タッチ操作、音声、メーター連携の総合検証は今後の課題です。

## エディション

| | HuaPlay 通常版 | HuaPlay CS11 実験版 |
| --- | --- | --- |
| Android | 7.0+（API 24+） | 4.4+（API 19+） |
| 主な対象 | BYD DiLink などの対応車載端末 | Lynk & Co CS11 車載端末 |
| バージョン | 0.2.22（上流版） | 0.9-experimental |
| Gradle モジュール | `:mobile` | `:cs11`（`-Pcs11` で有効化） |
| 検証状況 | [上流の互換性記録](docs/COMPATIBILITY.md) | 実車での総合検証待ち |

両エディションのアプリケーション ID は異なります。互換性は車載端末のファームウェア、ハードウェア、iOS のバージョンに依存します。

## 主な機能

- USB と無線 CarPlay。対応端末では Wi-Fi Direct、車載ホットスポット、既存の Wi-Fi ネットワークが利用可能。
- 解像度、フレームレート、昼夜モード、画面設定の調整。
- メディア音声、ナビ案内、通話、マイク、対応するステアリングスイッチ。
- ファームウェアが対応するメーターナビゲーションとメディア情報の連携。
- ローカルでの接続・映像・音声診断とレポートの手動エクスポート。

CS11 には Android 4.4 向けの lwIP による USB 直接接続、旧 Android 向けの音声・映像処理、キー割り当て、起動時の接続と再接続のオプション、実験的なメーター案内を実装しています。初回のテストは 1280×720、30 FPS、H.264 が目安です。

中国語資料：[CS11 利用ガイド](docs/CS11.zh-CN.md) · [実機情報](docs/CS11-DEVICE.zh-CN.md) · [開発ロードマップ](docs/CS11-ROADMAP.zh-CN.md)。

## ソースからのビルド

JDK 25、Android SDK Platform 37、Build-Tools 36.0.0、Platform-Tools、NDK 28.2.13676358 が必要です。CS11 ではさらに NDK 25.2.9519653 を使用します。`ANDROID_HOME` またはローカルの `sdk.dir` を設定してください。

```bash
git clone https://github.com/hushaohua21/HuaPlay.git
cd HuaPlay
./gradlew :mobile:assembleDebug
./gradlew -Pcs11 :cs11:testDebugUnitTest :cs11:assembleDebug
```

| エディション | APK 出力先 |
| --- | --- |
| 通常版 | `mobile/build/outputs/apk/debug/mobile-debug.apk` |
| CS11 | `cs11/build/outputs/apk/debug/cs11-debug.apk` |

iPhone への実際の接続には、有効なアクセサリ認証が必要です。Git リポジトリには認証鍵や Android の署名鍵は含まれません。利用権限のある認証ファイル `certificate.p7b` と `identity.pk8` をローカルの `asset/offline-mfi/` に配置できます。通常版の実車テスト用パッケージは `./gradlew :mobile:assembleStandaloneDebug` で構築し、CS11 ではアプリ内からのインポートにも対応します。APK 内の秘密鍵は抽出可能です。[ビルド手順](docs/BUILD.md) と [セキュリティ情報](SECURITY.md) を参照してください。

## ドキュメントと不具合の報告

- [インストールと接続](docs/INSTALL.md)
- [互換性とトラブルシューティング](docs/COMPATIBILITY.md)
- [既存の Wi-Fi／同一 LAN](docs/EXISTING_WIFI.md)
- [プライバシーと診断](docs/PRIVACY.md)
- [上流の検証記録](docs/VALIDATION.md)
- [HuaPlay Issues](https://github.com/hushaohua21/HuaPlay/issues)

不具合を報告するときは、車種、車載端末、ファームウェアと Android バージョン、iPhone と iOS バージョン、接続方式、再現手順、発生時刻を記載してください。診断レポートは共有前に個人情報を確認してください。

## ライセンスと謝辞

DiPlay、xcertplay、[DiAuto](https://github.com/shihabal3amri/DiAuto) と貢献者の皆様に感謝します。本プロジェクトは [GPL-3.0](LICENSE) を継承し、DiAuto 派生の UI には [AGPL-3.0](docs/licenses/DiAuto-AGPL-3.0.txt) が適用されます。その他のコンポーネントについては [第三者ライセンス](docs/THIRD_PARTY_NOTICES.md) と [lwIP ライセンス](cs11/src/main/assets/licenses/lwip.txt) を参照してください。

HuaPlay は独立した実験的なオープンソースプロジェクトであり、Apple CarPlay の認証を受けていません。Apple、Lynk & Co、Geely、BYD との公式な関係はありません。CarPlay および関連商標は各権利者に帰属します。
