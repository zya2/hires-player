# HiRes Player — プロトタイプ仕様 (v0.1.0)

設計方針書「ANDROID AUDIO PLAYER ARCHITECTURE」に対する実装仕様。
方針: **実装できるものは全部実装する。できないものは、できない理由と
代替経路を明記し、UIやドキュメントで偽らない。**

## DAC対応方針 — 「広範囲のDAC」への答え

カスタムUSBドライバ（アイソクロナス転送の自前実装）は採らない。
理由: Androidの公開USBホストAPIにはアイソクロナス転送がなく、
対応DACが機種ごとに不安定になり「広範囲」と正反対になるため。

代わりに、OSのUSB Audio Classルーティングを最大限活かす:

1. 接続された出力デバイスを列挙し、ユーザーが明示選択できる
   (`AudioManager.getDevices` + `AudioTrack.setPreferredDevice`)。
   UAC1/UAC2準拠のDACはメーカー・価格帯を問わずここに出る。
2. デバイスが申告する対応サンプリングレート (`AudioDeviceInfo.getSampleRates`)
   を読み、出力モードに応じてレートを決める。
3. AudioTrackをそのレートで直接開く (float / LOW_LATENCY)。
   これにより、DACが対応するレートでは Androidミキサーの
   48kHz固定リサンプルを回避する。

### 安価な有線イヤホンDACで音が良くなる仕組み (Powerampと同じ原理)

- **ミキサー回避**: 安価なドングルDAC (CX31993系など) は 44.1kHz系も
  扱えるのに、通常のアプリ再生ではOSミキサーが48kHzへ変換して渡す。
  ソースのレートで直接開くことで、この変換を消す。
- **高品質SRC**: DACの最大レートへ上げる場合も、内蔵の安いSRCではなく
  Blackman窓sincリサンプラー (32タップ) で変換する。
- **ヘッドルーム管理**: プリアンプ + ソフトリミッターで、EQで持ち上げても
  クリップ (デジタル歪み) しない。安価なDACほどクリップに弱い。
- **float処理**: DSP内部は浮動小数点で処理し、量子化は最後の1回だけ。

## 実装済み

| 領域 | 内容 |
|---|---|
| デコード | MediaExtractor + MediaCodec (FLAC/WAV/MP3/AAC/M4A/Ogg/Opus — 端末対応形式) |
| 出力 | AudioTrack 直接出力。レート明示、float、LOW_LATENCY、優先デバイス指定 |
| 出力モード | ダイレクト (ソースレート) / アップサンプル (DAC最大レート＋sinc SRC) / 互換48k |
| DSP | 10バンド パラメトリックEQ (RBJ peaking)、プリアンプ、クロスフィード、ソフトリミッター、全バイパス |
| バイパス | バイパス＋レート一致時はデコードPCM16を無加工で送る直接経路 |
| ライブラリ | MediaStore一覧 + SAFファイルピッカー |
| 再生 | 再生/一時停止/停止/シーク、フォアグラウンドサービス + 通知 |
| 文字起こし分岐 | デコード直後 (DSP前) から分岐し、SPSCリングバッファ経由で16kHzモノラルWAV化。再生スレッドは絶対にブロックしない (溢れたらドロップして数える) |
| 文字起こし | OpenAI互換APIクライアント (OpenAI / 自前faster-whisperサーバー等)。multipart送信、text抽出 |
| 設定 | EQ等は即時反映。API設定は端末内SharedPreferencesに保存 |

## 未実装 (理由つき)

| 項目 | 理由 / 予定 |
|---|---|
| DSD (DoP/Native) | 平台デコーダが扱えない。FFmpeg+NDKコア導入時 (Phase 2) に対応 |
| 24bit完全ビットパーフェクト | 端末により平台デコーダが16bitへ丸める場合がある。同じくNDKコアで解決 |
| ALAC | 端末依存 (対応機では再生できる) |
| whisper.cpp オンデバイス | ネイティブlib + モデル (75MB〜) が未同梱。`Transcriber` インターフェースに差し込む設計済み |
| Demucs音源分離 | 端末リアルタイムは非現実的。やるなら事前処理 or サーバー側 |
| カスタムUSBドライバ | 上記方針により不採用。対応範囲が狭くなるため |
| ギャップレス / ReplayGain | 次期候補。デコーダの事前オープンとメタデータ解析が必要 |

## 既知の制約

- 開発環境 (Muse の VM) には Android SDK がないため、コンパイル検証は
  GitHub Actions (`.github/workflows/build.yml`, Ubuntu + JDK 17) で行う。
  ローカル初回ビルドは Android Studio でも可能。
- AudioTrackのEXCLUSIVE/MM​AP相当は公開APIにない。低遅延モード +
  レート明示が公開APIでできる最良の近似であり、機種により
  ミキサーを完全に回避できない場合がある (出力情報欄に実際の
  出力レートを表示するので、成立しているかはそこで確認できる)。
- モノラル音源のバイパス直接経路は float 経由にフォールバックする。
