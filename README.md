# ClipNest Android — フルアプリ＋端末内RVC

AQUOS R8 Pro（ARM64 / Android 13以降）向けの個人用Androidプロジェクトです。
`mobile` はPC版ClipNestのUI・検索・再生・ライブラリ・プレイヤー機能と、Android端末内RVCを統合したフルアプリです。
`app` はRVC単体の開発・比較用Labとして残しています。通常利用で入れるのは `mobile` のAPKです。

既存の `youtube_lite_app`は読み取り元として再利用し、PC版のDB・履歴・設定・モデルをAPKにコピーしません。公開版の配布物にも変更を加えません。

## フル版で利用できるもの

- YouTube検索、追加候補、ホームのおすすめ、関連動画、チャンネル概要。
- 音声再生、自動再生、キュー、A-Bリピート、ブックマーク、履歴、登録チャンネル、ローカルライブラリ。
- EQ、Audio Lab、3D Audio、Spectrum Analyzer、Stereo Pan、Sleep Timer、音量ブースト。
- 速度変更。AudioWorkletが動くSystem WebViewでは独立ピッチ／WSOLA、動かないWebViewではAndroid標準の音程保持再生へ5秒で自動切替。
- 字幕不要の人声分離＋RVC声変換。「最速（軽量分離＋軽量音程）」「高速（軽量分離＋RMVPE）」「高品質（MDX-Net＋RMVPE）」を画面で選択可能。既定では最初の22秒を5.5秒×4区間として2本ずつ準備してから再生し、その後も共有ONNXセッションの2本並列パイプラインで常に2区間先まで準備。開始を早める11秒設定も選択可能。
- 変換が再生位置に間に合わない場合は停止せず、その区間だけ原音を再生。準備済み区間へ到達すると50msでRVC音声へ自動復帰し、失敗した先読みは3秒間隔で再試行。
- AQUOS R8 Proでは、実機比較で最速だったONNX Runtime CPU 8スレッドとQualcomm向けKleidiAIカーネルを使用。NNAPI版より連続処理が速く、FP16／INT8化による互換性・音質低下も避けます。
- アプリ内でyt-dlpの版確認・公式SHA-256検証付き更新・同梱版への復元。
- DB、履歴、設定、モデル、キャッシュはAndroidのアプリ専用領域に保存。PCは不要。

YouTubeの検索・公開情報・メディア取得には端末のインターネット接続を使います。RVC推論とライブラリ管理は端末内で行います。
VOICEVOXエンジンとWhisperのARM64ランタイムは未同梱のため、動かないPC向け吹替モジュールはAndroid UIに表示しません。

## RVC Lab（開発・比較用）

- PC上のPythonサーバーを必要としないJavaネイティブ画面とONNX Runtimeによる端末内推論。
- UVR-MDX-NET-Voc_FTによる人声分離、ContentVec、RMVPE、RVC v2（HiFi-GAN / F0あり）の4段階。
- 5.5秒の内蔵日本語サンプル、または選択したWAVの先頭5.5秒を変換。
- 元音声・変換音声＋BGM・変換した声のみの聴き比べ。
- 音程補正（±12半音）、初回／2回目の処理時間、実時間係数、診断JSONの保存。
- 中止、画面を離れた際の自動中止、音声フォーカス喪失時の停止。
- ハッシュ検証付きのAndroid用モデルパック取り込み。ZIPのパス遡り、重複ファイル、サイズ超過を拒否。

RVC Labモジュール単体にはINTERNET権限がありません。

## 現在の制限

- 画面を離れると再生とRVC変換を停止します。バックグラウン再生は未対応です。
- RVCはCPUで5.5秒ずつ2本並列処理します。既定の「安定優先」は最初の22秒をバッファし、「早く開始」は11秒をバッファします。再生中は常に2区間先まで先読みします。標準の最速モードは左右中央に定位した声を短時間周波数解析で抽出し、音程を軽量自己相関で推定します。高速モードは音程だけRMVPE、高品質モードは分離もMDX-Netを使用します。
- 任意の `.pth` / `.index` のスマホ上での直接取り込み、FAISS index検索。
- Qualcomm QNN/HTP向けに校正した量子化モデルによるNPU最適化。現在の浮動小数点モデルはCPUで処理します。
- 高品質モードは長時間の連続変換で再生速度に追いつかず、先読み待ちが発生します。最速／高速モードはA301SHの短時間実測では再生速度を上回りますが、発熱時や複雑な音源では待ちが発生する可能性があります。

人声分離とRVCのモデル構造を勝手に軽量モデルへ置き換えることはしていません。
FFT / 逆FFT、Mel計算、48HzハイパスはJavaへ移し、PyTorch/SciPyの数値と比較します。
MDXの7680点FFTは固定形状の15×512 mixed-radix実装、サンプルレート変換は同じwindowed-sinc係数をキャッシュし、毎区間の再計算を避けます。
推論スレッド数は端末のCPU数から2〜8の範囲で自動選択し、モデルは無操作2分後まで再利用します。モデルはFP32のままで量子化していません。
ただし、スマホ版のサンプルレート変換はwindowed-sinc実装で、PC版のsoxr VHQとは異なります。
短い区間の境界条件もPC版の長時間再生とは異なるため、同一の音質や実時間再生は未保証です。

## AQUOSへフル版を送る（モデル内蔵の個人用APK）

今回のフル版APKは `.private/ClipNest-2.5.2-Android-Personal-arm64.apk` です。端末へコピーしてインストールします。
再ビルド時の出力先は `mobile/build/outputs/apk/debug/mobile-debug.apk` です。
APKは約980MiBあります。転送したAPK・インストール先・モデル展開用を合わせ、端末に4GB以上の空きを用意してください。
インストールに使うファイルアプリなどから確認された場合だけ、そのアプリの「不明なアプリのインストール」を許可します。
このAPKは開発用の署名で、ストア配布・一般公開用ではありません。

起動後はClipNestのホームが開きます。動画を検索・再生し、「拡張機能」で「RVC 声変換」をON、再生設定から「声を変えて再生」を押します。
ずんだもんモデルを内蔵しているため、利用時のPC接続、モデルのダウンロード、音声ファイルの準備は不要です。

USB接続で送る場合:

```sh
adb devices
adb -s 表示された端末ID install -r .private/ClipNest-2.5.2-Android-Personal-arm64.apk
```

## モデルを準備する（開発用Mac）

PC版の個人用RVC環境が必要です。インストール済みのモデル・エンジンは読み取りだけに使用します。
ONNX書き出し用パッケージは `.export-deps` に隔離し、PC版のPython環境へは追加しません。

```sh
uv pip install --python '/Users/miyashita/Library/Application Support/ClipNest/rvc/runtime/bin/python' \
  --target .export-deps --no-deps onnx==1.19.0 onnxruntime==1.22.1 protobuf==6.32.1 \
  ml_dtypes==0.5.3 coloredlogs==15.0.1 humanfriendly==10.0 flatbuffers==25.2.10

PYTHONPATH="$PWD/.export-deps" \
  '/Users/miyashita/Library/Application Support/ClipNest/rvc/runtime/bin/python' \
  tools/export_mobile.py \
  --rvc-root '/Users/miyashita/Library/Application Support/ClipNest/rvc' \
  --mdx-model .private/mdx/UVR-MDX-NET-Voc_FT.onnx \
  --output .private/assets/models
```

デフォルトは既存の個人用ずんだもんモデル。別の標準RVC v2モデルは `--model-id ID` で指定します。
書き出しの各段階でONNXの構造、出力形状・有限値、決定的なモデルの数値誤差を検証します。
RVCの音声合成用のノイズも入力に分離し、同じノイズでPyTorchとONNXの数値を比較します。
実際の再生では毎回新しいノイズを生成します。
4モデルすべて成功した時にだけ `manifest.json` を生成します。

同梱する分離モデルは `UVR-MDX-NET-Voc_FT.onnx`（SHA-256 `534b2070fcc7df514b13ef660dc8cbb328679c2374d04354a5c42bb14ecce111`）です。

アプリに内蔵せずに取り込みたい場合:

```sh
python3 tools/package_models.py .private/assets/models .private/clipnest-zundamon-mobile.zip
```

モデルパックは信頼できる作成者のものだけを使用してください。
SHA-256は破損・取り違えの検出用で、第三者による安全性・真正性の保証ではありません。
モデルには個人利用の条件があります。生成したモデルパックやモデル内蔵APKを公開しないでください。
[モデル配布元](https://huggingface.co/kuwacom/RVC-Models) / [関連利用条件](https://zunko.jp/multimodal_dev/login.php)

### 32kHz再学習モデル（実験用）

既存のずんだもん出力約4.88分を教師データにし、ApplioでRVC v2 / F0あり / 32kHzモデルを20エポック再学習しました。元の40kHzモデルは変更せず、推論用チェックポイントを別IDとして登録しています。

```sh
'/Users/miyashita/Library/Application Support/ClipNest/rvc/runtime/bin/python' \
  tools/register_trained_rvc.py \
  '/Users/miyashita/Documents/projects/voice-character/Applio/logs/clipnest-zundamon-mobile-32k/clipnest-zundamon-mobile-32k_20e_500s.pth' \
  --rvc-root '/Users/miyashita/Library/Application Support/ClipNest/rvc' \
  --name 'ずんだもん Mobile 32k（個人用）' \
  --parent-sha256 faf5a0e7bbfcec4493458b513b03db9b1d530ababdbfc6f9e8e6314e10c9634b \
  --source 'https://huggingface.co/kuwacom/RVC-Models' \
  --terms 'https://zunko.jp/multimodal_dev/login.php'
```

登録ツールは`weights_only=True`で推論チェックポイントを検査し、SHA-256由来の新規ディレクトリへ保存します。既存モデルは上書きしません。Android用書き出しでは`export_mobile.py --model-id 6a4e7960ec345e50780b06752cec04c9`を指定します。

A301SHでの同条件比較では、5.5秒区間のウォーム変換が32kHz版5.99秒、現行40kHz版5.61秒でした。32kHz版は全AndroidテストとPyTorch対ONNX数値検証に成功しましたが、速度改善がなかったため既定モデルにはしていません。個人用の実験パックは`.private/clipnest-zundamon-mobile-32k-experimental.zip`に保存しています。

## ビルド

JDK 17以降、Android SDK Platform 35 / Build Tools 35.0.0、Gradle 8.13が必要です。
`local.properties` に `sdk.dir=/実際の/Android/sdk` を設定するか、Android StudioからSDKを指定してください。
依存ライブラリの初回取得にはネットワーク接続が必要です。利用時の端末内RVCには不要です。

```sh
./gradlew --no-daemon testDebugUnitTest lintDebug assembleDebug
# 個人用モデルを内蔵したClipNestフル版:
./gradlew --no-daemon -PpersonalModels=true :mobile:assembleDebug
# RVC Lab単体:
./gradlew --no-daemon -PpersonalModels=true :app:assembleDebug
```

内蔵APKを作る前に `.private/assets/models/manifest.json` と `.private/assets/sample.wav` を準備します。
サンプルは任意の5.5秒・44.1kHz・ステレオPCM16 WAVで置き換え可能です。
モデルなしのAPKではモデルパックとWAVをファイル選択で取り込んでください。
フル版の生成先: `mobile/build/outputs/apk/debug/mobile-debug.apk`。
Labの生成先: `app/build/outputs/apk/debug/app-debug.apk`。

## テスト

PC側でAndroidの実際のJava DSPを実行し、PyTorch/SciPyとの比較を行えます。

```sh
'/Users/miyashita/Library/Application Support/ClipNest/rvc/runtime/bin/python' tools/test_dsp.py
```

ARM64のAndroid実機またはエミュレーターで、推論と画面操作のテストを実行できます。
モデル内蔵ビルドでは4モデルの実際の推論を使います。モデルなしビルドでは推論テストをスキップします。
接続テストでは通常利用版を消さないよう、使い捨ての `jp.clipnest.android.personal.testtarget` パッケージを自動使用します。

```sh
./gradlew --no-daemon -PpersonalModels=true :mobile:lintDebug :mobile:assembleDebug :mobile:connectedDebugAndroidTest
# 接続先が複数ある場合は各adbコマンドに -s 対象のシリアル番号 を指定:
adb install -r mobile/build/outputs/apk/debug/mobile-debug.apk
```

実機ではUSBデバッグを許可して `adb devices` に端末が表示された後、次を実行します。

```sh
adb install -r mobile/build/outputs/apk/debug/mobile-debug.apk
```

1. 「内蔵モデルを準備」を押す。初回はモデルをアプリ専用領域へ展開します。
2. サンプルのまま「声を変えて計測」を押す。変換中は画面を開いておきます。
3. 3種類の再生で声・BGM・再生時間を比較します。
4. 「2回計測する」を有効にすると、初回とモデルを読み込んだ後の結果を分けて保存できます。
5. 「診断結果を保存」でJSONを保存できます。音声・ファイルのURIは含みません。

実時間係数は「処理秒数 ÷ 音声秒数」です。1以下でも、長時間の発熱後に同じ速度が維持できるとは限りません。
現状の変換結果は再試行・入力変更時にUIから破棄され、ファイルはアプリのキャッシュ内で再利用されます。
アプリ削除で取り込んだモデルとキャッシュも削除されます。元のインポートファイルは変更しません。

## Android実行時の互換性・メモリ対策

- ONNX Runtime 1.29.0を使い、AQUOS R8 Proでは8スレッド・CPU・元の浮動小数点モデルで実行します。
- CPU arenaとmemory patternを無効化し、4セッションの作業用メモリが保持され続けることによる2回目の強制終了に対処しています。モデル本体は同じ計測内で再利用します。
- M5ホストのARM64 AndroidエミュレーターではSME命令の例外を避けるためKleidiAIを無効化し、Qualcomm実機では有効化します。
- 推論ライブラリが追加する通信権限はマニフェスト結合時に除去し、テレメトリーも無効化しています。完成APKにINTERNET権限がないことをテストします。

## 確認結果（2026-09-17）

- 4つのONNXモデルすべてで書き出し・形状・有限値・PyTorchとの数値比較に成功。
- Androidと共通のJava DSPをPyTorch / SciPyと比較し、FFT・逆FFT・Mel・ハイパスのテストに成功。
- Androidビルド・JUnit 4件に成功。Lintはエラー0件（ツール更新・翻訳などの警告5件）。APK署名の検証と通信権限がないことの確認にも成功。
- Android 15 / ARM64 / RAM 6GBのエミュレーターで、端末内4段階推論と2回連続変換、5.5秒の出力長、画面からの3種類の音声再生・停止・中止、ZIPのパス遡り拒否を確認。Androidテストは全件成功。
- 4コアエミュレーターではNNAPIアクセラレータがなく、負荷後の5.5秒×2区間は約24.37秒でした。**AQUOSのNNAPI性能予測ではなく、実時間変換の結果でもありません。**
- 接続したA301SH（SM8550）では、5.5秒のウォーム変換が約15.58秒、5.5秒×2本の並列変換が約23.04秒でした。従来構成の約67.11秒から約66%短縮しています。NNAPI版は約23.79秒でCPU版より遅いため採用していません。
- 軽量なセンター抽出を使う高速モードでは、5.5秒のウォーム変換が約7.63秒、5.5秒×2本が約10.57秒でした。11秒分を11秒未満で準備できるため、先読み後の連続再生が可能です。MDX-NetよりBGMや効果音が変換音声へ混ざりやすいトレードオフがあります。
- 軽量音程推定も使う最速モードでは、5.5秒のウォーム変換が約5.60秒、5.5秒×2本が約8.56秒でした。高速モードからさらに約19%短縮します。中間WAVを32-bit floatから16-bit PCMへ変更して、キャッシュ・転送・デコード量も半減します。高速な音程変化ではRMVPEより誤判定しやすくなります。
- ContentVecは16kHz、RVC声生成は40kHzの固定モデルです。再生用サンプリングレートだけを下げても推論量が変わらず、再サンプリング処理と音質劣化が増えるため採用していません。
- 32kHzのRVC v2モデル自体も再学習して実機比較しましたが、5.5秒区間は5.99秒で、現行40kHzモデルの5.61秒より約6.6%遅かったため実験用に留めています。サンプル数を減らしてもContentVecとモデルの主要な層構成は同じため、端末全体の処理時間は短くなりませんでした。
- RVC変換の遅れによる無音停止は原音フォールバックで回避します。YouTube配信自体の通信停止、端末の音声デバイス停止、OSによるアプリ終了までは回避できません。
- 開始前の先読みは既定で22秒です。5.5秒区間を最大2本だけ並列実行して端末を過負荷にせず、4区間がそろってから再生します。待ち時間を短くしたい場合はRVC画面の「開始前の先読み」を11秒へ変更できます。
- FP16候補は最大相対RMS誤差約1.27%でしたが、Android CPU版ONNX RuntimeがFP16 GELUを実行できず不採用。INT8候補はContentVecで約27%の相対RMS誤差が生じたため、音質を守る目的で不採用です。
- 旧4秒版では、実YouTube検索、M4A再生（19.06秒）、RVCの2区間、モデル再利用、変換音声とBGMのWAV、シーク後の再生を一連で確認。5.5秒版では同じAPI・再生統合テストが成功しています。
- テストAVDのSystem WebViewでAudioWorkletの初期化が完了しないケースを確認。5秒でAndroid標準の音程保持付き0.8倍再生へ自動切替することを確認。

A301SH実機で推論速度とバックエンド比較を確認済みです。長時間の発熱・電池・イヤホンでの聴感は継続確認が必要です。
個人用の検証ログ・モデル・APKは `.private/` または除外済みのビルドディレクトリ内に置きます。

## 技術資料

- [ONNX Runtime Android](https://onnxruntime.ai/docs/install/#install-on-android)
- [ONNX Runtime Mobile](https://onnxruntime.ai/docs/tutorials/mobile/)
- [AGP 8.11 / Gradle互換性](https://developer.android.com/build/releases/agp-8-11-0-release-notes)
- [AQUOS R8 Pro仕様](https://jp.sharp/k-tai/23summer/spec-r8pro.html)
