# HiRes Player (prototype)

Poweramp級の高音質再生と文字起こし分岐を統合する Android アプリの
プロトタイプ。設計の詳細と「できる/できない」の切り分けは
[SPEC.md](SPEC.md) を参照。

## 特徴

- **広範囲DAC対応**: UAC1/UAC2 の USB DAC を OS ルーティング経由で
  列挙・選択し、DACの対応レートで AudioTrack を直接開く。
  安価な有線ドングルDACでも、ミキサーの48kHz変換を回避して再生できる。
- **出力ドライバー**: 自作ネイティブAAudioエンジン (NDK/C++、EXCLUSIVE/Float/
  低レイテンシ、実測表示つき) と AudioTrack を選択可能 (自動/AAudio/AudioTrack)
- **出力モード**: ダイレクト / アップサンプル (窓sinc高品質SRC) / 互換48kHz
- **DSP**: 10バンドEQ (Q=1.50)、トーン (低音/高音)、バランス、プリアンプ、
  クロスフィード、リミッター、全バイパス (バイパス時はPCM16無加工の直接経路)
- **オーディオ情報**: Poweramp風の信号チェーン表示 (トラック→デコーダー→
  リサンプリング→DSP→出力→デバイス) と忠実度/DSPスコア
- **出力詳細設定**: Float32/PCM16切替、TPDFディザ、バッファ倍率、
  リサンプラーカットオフ (97%標準)、短いフェード
- **UI**: ダークテーマのカード型レイアウト。下部ナビで
  音楽 / DSP / 設定 / 情報 の4ページに分離
- **再生**: キュー、次へ/前へ、シャッフル、リピート、自動送り、
  2系統オーバーラップの本物のクロスフェード (2秒/5秒)
- **表示/その他**: アルバムアート、FFTスペクトラム、ライブラリ検索、
  テンポ変更、アプリ内音量、スリープタイマー、設定は自動保存
- **Poweramp級の追加分**: 波形シークバー、ReplayGain (自前タグ解析)、
  埋め込み歌詞表示、ステレオ拡張、リバーブ、EQプリセット、
  出力レート選択 (Follow Track/48k/96k/192k)、ディザ選択
  (なし/TPDF/ノイズシェーピング)、USBビットパーフェクト
  (Android 14+ AudioMixerAttributes、対応端末+USB DAC時)
- **文字起こし分岐**: デコード直後の音を16kHzモノラルWAVに分岐録音し、
  OpenAI互換APIで文字起こし
- USB排他出力: decent-player の MIT UAC2 ドライバ同梱 (usbdevfs 直接転送、
  Android の音声スタックを全バイパス)。詳細は THIRD_PARTY_NOTICES.md
- その他の外部依存ライブラリなし (プラットフォームAPI + NDK/AAudio)、Android 10+、arm64

## ビルド

GitHub Actions でもビルドできる (`.github/workflows/build.yml`):
push / 手動実行で Ubuntu + JDK 17 上で `assembleDebug` が走り、
成果物 `hires-player-debug-apk` として APK がダウンロード可能になる。
手元の PC に Android Studio がなくても APK が手に入る。

ローカルでは Android Studio で開くか:

```
./gradlew assembleDebug
```

APK は `app/build/outputs/apk/debug/app-debug.apk` に生成される。

## 使い方

1. ライブラリから曲を選ぶか「ファイルを開く」で音源を選ぶ
2. USB DACを挿すと「出力デバイス」に現れるので選択する
   (挿した直後は画面を開き直すと確実)
3. 出力情報欄で、実際の出力レートとSRCの有無を確認できる
4. EQやクロスフィードは再生中でも即時反映される
5. 文字起こし: 「分岐録音」をONにして再生 → 終了後、API設定を入れて
   「分岐録音を文字起こし」を押す

## ライセンス

MIT
