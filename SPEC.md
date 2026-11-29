# HiRes Player — プロトタイプ仕様 (v0.7.4)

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
| 出力 | 2ドライバー構成 (AudioSink抽象化)。①自作ネイティブAAudioエンジン (下記) ②AudioTrack 直接出力 (レート明示、float、LOW_LATENCY、優先デバイス指定)。ドライバー選択: 自動 (AAudio優先) / AAudio / AudioTrack。デバイスを明示選択した場合はルーティングのためAudioTrackを使う |
| ネイティブ出力 | NDK/AAudio の C++ エンジンを自作 (app/src/main/cpp/native_sink.cpp、外部ライブラリなし)。LOW_LATENCY、EXCLUSIVE要求 (不可ならSHAREDへ自動降格)、Float要求 (不可ならPCM16)、セッションID割当、ロックフリーリングバッファ経由でKotlin側DSP出力を供給。実際の共有モード/フォーマット/実レート/xRun回数をチェーン表示に実測表示。AAudioに無いためテンポ変更はこのドライバーでは無効 |
| 出力モード | ダイレクト (ソースレート) / アップサンプル (DAC最大レート＋sinc SRC) / 互換48k |
| DSP | 10バンド グラフィックEQ (RBJ peaking, Q=1.50)、トーン (低音90Hz Q0.80 / 高音10kHz Q0.60 シェルフ)、バランス、プリアンプ、クロスフィード、ソフトリミッター、全バイパス |
| フェード | 曲の開始/終了への短いフェード (なし / 250ms / 1秒)。曲同士のクロスフェードではない |
| 出力詳細 | Float32 / PCM16 切替、PCM16時のTPDFディザ、バッファ倍率 (1x/2x/4x)、リサンプラーカットオフ (90/95/97/99%)、AudioTrackレイテンシ表示 |
| オーディオ情報 | Poweramp風の信号チェーン表示 (ライブラリ→トラック→デコーダー名→リサンプリング→DSP→音量→出力→デバイス) + 忠実度/DSPスコア (処理内容からの目安) |
| UI | ダークテーマのカード型レイアウト |
| ページ構成 | 下部ナビで4ページに分離: 音楽 (プレイヤー+ライブラリ) / DSP / 設定 (出力+文字起こし) / 情報 (オーディオ情報チェーン) |
| キュー再生 | ライブラリをキューとして次へ/前へ、自動送り、シャッフル、リピート (OFF/全曲/1曲) |
| クロスフェード | 曲間で2系統のエンジン (別AudioTrack) をオーバーラップさせ、ゲインを相補的にランプさせる本物のクロスフェード (なし/2秒/5秒)。DSPバイパス直接経路ではゲインランプが効かず単純オーバーラップになる |
| 表示 | アルバムアート+タイトル/アーティスト/アルバム (MediaMetadataRetriever)、FFTスペクトラム (Visualizer、RECORD_AUDIO許可時) |
| その他 | テンポ (AudioTrack PlaybackParams 0.5–2.0x)、アプリ内音量 (DVC相当、DSP内で適用。バイパス直接経路では無効)、スリープタイマー (15/30/60分)、ライブラリ検索 |
| 設定保存 | EQ/トーン/バランス/プリアンプ/音量/テンポ/出力設定などを SharedPreferences に保存し、次回起動時に復元 |
| 波形シークバー | Poweramp signature の波形表示。裏で全曲デコードして240点ピークを算出・キャッシュし、再生済み部分を色分け。タップ/ドラッグでシーク |
| ReplayGain | ID3v2 TXXX / FLAC Vorbisコメントを自前パースして REPLAYGAIN_TRACK_GAIN を取得し、DSPで適用 (ON/OFF、値はチェーン表示)。アルバムゲイン/ピークによるクリップ防止は未対応 (リミッターで代替) |
| 歌詞 | ID3 USLT / FLAC LYRICS の埋め込み歌詞をプレイヤーに表示。同期歌詞 (LRC) と外部検索は未対応 |
| DSP追加 | ステレオ拡張 (サイド信号ブースト)、リバーブ (Schroeder型、ルーム/ホール)、EQプリセット9種 |
| 出力レート選択 | 自動 / トラックと同一 (Follow Track) / 48k / 96k / 192k 固定 |
| ディザ選択 | なし / TPDF / ノイズシェーピング (1次誤差帰還) |
| AAudio EXCLUSIVE再挑戦 | 実機でSHARED降格したため、デバイス実バースト (AudioManager PROPERTY_OUTPUT_FRAMES_PER_BUFFER) にコールバックサイズを合わせる試行をネイティブ側の試行順序に追加。取れるかは端末ポリシー依存 |
| USBビットパーフェクト | Android 14+ の公式ロスレスUSB経路 (AudioMixerAttributes)。ONで AudioTrack 固定+DSPバイパス+ソースレート+PCM16 直接経路、USB DAC (選択デバイス、無ければ最初のUSBシンク) へ BIT_PERFECT ミキサー属性を設定し、情報ページに適用/非対応を表示。端末HAL側の対応が必須 (Pixel 8以降等) で、非対応端末では通常経路に降格 |
| USB排他出力 (UAC2ドライバー) | decent-player の MIT ドライバ (decent-usb-audio-driver) を同梱。usbdevfs アイソクロナス転送で AudioFlinger/AudioTrack/AAudio/カーネル snd-usb-audio を全てバイパスし、DAC へ直接 PCM を送る (リサンプリング・ミキサー・システム音量なし)。ドライバー選択で「USB排他」を選ぶと USB 許可を求め、曲ごとに DAC クロックをソースレートへ SET_CUR。失敗時は通常経路へ自動降格。クロスフェード併用時は2台目のエンジンがデバイスを掴めず通常経路になる。詳細は THIRD_PARTY_NOTICES.md |
| USB排他 v0.7.1 安全化 | 実機初回 (Galaxy S25 + TTGKモジュール系ドングル VID 3302/PID 29E3) で大ノイズ。対策: ①alt は最高ビット深度でなく 16bit PCM 一致のものを選択 (DSD raw alt へ PCM を流す事故の防止) ②オープン前に USB ポートリセット (この系統は Linux カーネルに FORCE_IFACE_RESET+IFACE_DELAY の quirk 登録あり) ③SET_CUR 後に GET_CUR でレート読み戻し、不一致なら再生せず降格 ④失敗時は必ずデバイスを OS へ返却 ⑤情報ページに VID/PID 表示 |
| USB排他 v0.7.4 | v0.7.3 実機ログで確定した2件: ①ドライバのフォーマット解析がオフセット違いでビット深度を「2」と誤読し、ネイティブ変換が全データを無言で捨てて曲が一瞬で終わっていた → UAC1 形式記述子の正しいオフセット (subslot=[5], bits=[6]) に修正＋シンク側で 16/24/32 以外を16へ補正。②clockSource=-1・GET_CUR失敗からこのドングルは **UAC1** と判明 → レート設定をエンドポイント宛 SET_CUR (3バイト) に切替、GET_CUR 読み戻し検証も対応 |
| USB排他 v0.7.3 | v0.7.2 診断で判明: v0.7.1 の USB ポートリセット後にデバイスが再列挙され、古い UsbDevice ハンドルでは再オープンできず失敗していた。リセットを撤去し、alt 選択とレート検証のみに絞る |
| USB排他 v0.7.2 診断 | v0.7.1 実機では安全策が働き通常経路 (AudioTrack) へ降格したが理由が画面で分からなかったため、オープン試行のステップログ (許可/alt/SET_CUR/GET_CUR/CLOCK_VALID/失敗理由) を情報ページの出力デバイス欄に表示 |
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
| 24bit完全ビットパーフェクト | 端末により平台デコーダが16bitへ丸める場合がある。同じくNDKコアで解決 (USB 16bit ビットパーフェクト自体は対応端末のみ実装済み) |
| ALAC | 端末依存 (対応機では再生できる) |
| whisper.cpp オンデバイス | ネイティブlib + モデル (75MB〜) が未同梱。`Transcriber` インターフェースに差し込む設計済み |
| Demucs音源分離 | 端末リアルタイムは非現実的。やるなら事前処理 or サーバー側 |
| カスタムUSBドライバ | 上記方針により不採用。対応範囲が狭くなるため |
| OpenSL ES 出力 | Androidで非推奨 (deprecated) の旧API。AAudioが上位互換のため実装しない |
| USB排他 (Exclusive) 出力 | v0.7.0 で decent-player の MIT ドライバを土台に実装 (上記)。UAC1 のみの DAC や DSD (DoP) は今後の課題 |
| Samsung UHQA等のメーカー専用ハイレゾ経路 | メーカー独自仕様で公開されていないため再現不可。当アプリのAAudio EXCLUSIVE + Floatが公開API/NDKで可能な等価クラス |
| ギャップレス (完全シームレス) | クロスフェードなし設定時はデコーダ再オープン分の隙間が残る |
| パラメトリックEQ (帯域ごとのQ/フィルタ種変更) / AutoEQインポート | 次期候補。現行はグラフィック10バンド固定Q |
| Milkdrop系ビジュアライゼーション | 専用レンダラが必要なため見送り (スペクトラム表示で代替) |
| DSD再生 / ビットパーフェクト (完全) | FFmpeg/NDKデコーダが必要。平台デコードは16bit化する場合がある |

## 既知の制約

- 開発環境 (Muse の VM) には Android SDK がないため、コンパイル検証は
  GitHub Actions (`.github/workflows/build.yml`, Ubuntu + JDK 17) で行う。
  ローカル初回ビルドは Android Studio でも可能。
- AudioTrackのEXCLUSIVE/MM​AP相当は公開APIにない。低遅延モード +
  レート明示が公開APIでできる最良の近似であり、機種により
  ミキサーを完全に回避できない場合がある (出力情報欄に実際の
  出力レートを表示するので、成立しているかはそこで確認できる)。
- モノラル音源のバイパス直接経路は float 経由にフォールバックする。
