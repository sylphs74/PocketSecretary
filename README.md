# PocketSecretary（ポケットセクレタリー）

スマホに常駐する AI 秘書アプリ（Android）です。好きなキャラクターの画像からポケットセクレタリーを作り、ホーム画面やほかのアプリの上に住まわせて、ダブルタップで話しかけられます。

- 対応 OS：Android 12 以上（API 31〜）
- AI：OpenAI・Claude・Gemini・Perplexity・OpenAI 互換 API（OpenRouter／Ollama など）。**API キーは各自で用意**します
- ライセンス：パブリックドメイン（[CC0 1.0](LICENSE)）

<p align="center">
  <img src="docs/images/demo.gif" width="300" alt="ブラウザの上に常駐するポケットセクレタリーに、路線を尋ねて答えてもらう様子">
  &nbsp;&nbsp;
  <img src="docs/images/usage.png" width="300" alt="AI の使用量の画面。機能ごとのトークン数を 1 時間ごとの積み上げグラフで表示">
</p>
<p align="center"><sub>左：ブラウザの上に常駐し、タップに反応したり、会話で路線を調べたりする様子（一部を早送り）　右：AI の使用量（機能ごとのグラフ）</sub></p>

> 開発中のソフトウェアです。動作や画面は予告なく変わることがあります。

<details>
<summary><b>English summary</b></summary>

PocketSecretary is an Android app (Android 12+) that turns any character image — or a VRM/GLB 3D model — into an AI secretary that lives on your screen. It floats over other apps and your home screen, walks along screen edges and window tops, reacts to taps, and opens a chat on double tap.

- **Bring your own AI**: OpenAI, Claude, Gemini, Perplexity, or any OpenAI-compatible API (OpenRouter, Ollama, etc.). You use your own API keys, so you only pay for what you use, and the in-app usage screen shows token counts by feature and model.
- **Character creation**: generates a full-body image and poses (idle, sleeping, looking at a phone, working, …) with OpenAI (GPT Image) or Gemini. It can also render a VRM/GLB model, or use CC0 images found via Openverse.
- **Secretary tasks**: device actions (alarms, timers, apps, maps, calendar), notification summaries, scheduled AI questions and reminders, Gmail/Google Calendar and Office 365 integration (read and draft only, no sending or deleting), commute guidance near your stations, and browser automation that always asks before purchases, bookings, or sending.
- **Privacy**: conversation history and usage records stay on the device. Passwords are stored encrypted and never shown to the AI. Card details are never entered. See [docs/PRIVACY.md](docs/PRIVACY.md).
- **Permissions**: overlay (required to stay on screen), plus optional ones you can grant only for the features you use (usage access, notifications, notification access, microphone, location, accessibility).

The UI and documentation are in Japanese. The source code is released into the public domain under [CC0 1.0](LICENSE).

</details>

## 目次

- [できること](#できること)
- [インストール](#インストール)
- [初期設定](#初期設定)
- [権限と使い道](#権限と使い道)
- [外部サービスの準備](#外部サービスの準備)
- [拡張（コネクター）](#拡張コネクター)
- [データの扱い](#データの扱い)
- [ビルド](#ビルド)

## できること

**ポケットセクレタリー（キャラクター）**

- **3D モデルから作る**：VRM・GLB の 3D モデルを取り込むと、正面から見た全身の画像を描き（VRM は腕を下ろした姿勢に）、そこからポーズを作れます
- **キャラクターストア**：手元に画像が無くても、Openverse で自由に使える画像（CC0・パブリックドメイン）を探して、そこから作れます
- **画像から作る**：任意の画像から、OpenAI（GPT Image）か Gemini で全身のベース画像と「待機・寝る・スマホを見る・仕事」などのポーズを生成。上半身だけの画像から全身を補う、ちびキャラ化、背景透過も選べます。各ポーズは作り直し・自分の画像への差し替えも可能
- **常駐**：ほかのアプリの上へのフローティング表示とホーム画面ウィジェット。画面の端や窓の上を歩き、はしごのように登り降りし、足場がなくなると落ちます。ドラッグで移動、タップで反応、ダブルタップで会話
- **状態に応じた振る舞い**：画面 OFF・夜間・電池残量わずか → 寝る ／ SNS・動画 → スマホを見る ／ 仕事アプリ・AI 応答中 → 仕事 ／ 発熱 → 汗をかく
- **服の色をテーマに合わせる**：服の範囲を画像ごとに一度だけ AI で作り、アプリのテーマの色に服の色合いを合わせます（濃淡はそのまま）
- **手足の動き**：ポーズ画像の関節の位置を AI で一度だけ調べ、頭・腕・脚を関節ごとに動かします（手を振る、足をぶらぶら、タイピング など）
- **文字入力中**：キーボードが出ると入力欄の上に立ちます（任意のユーザー補助を ON にすると、入力欄にぴったり合わせます）
- **ウィンドウの上**：分割画面・ポップアップ表示のアプリのウィンドウの上に落とすと、その上端に乗り、ウィンドウが動けば一緒に動き、閉じれば落ちます（ユーザー補助が ON のとき）

**会話と秘書の仕事**

- **会話**：AI の接続先はキャラクターごとに選べます。別の AI へ自動で切り替えることはしません。回答の一部だけのコピー、出典は回答の最後にまとめて表示
- **端末操作**：アプリ起動・アラーム・タイマー・検索・地図・ライト・予定作成など。発信や予定の保存など、確定はアプリの画面で利用者が行います
- **通知の報告**：届いた通知を要約して吹き出しで知らせます。報告時間帯、アプリごとの優先度（重要・通常・記録のみ・報告しない）、認証コードの伏せ字に対応。読み上げはしません
- **定期実行**：AI への質問（例：毎朝 7 時に今日のニュース）・リマインダー・端末操作を、毎日／曜日／一定間隔／1 回だけ／毎月で実行。結果は吹き出しと会話履歴に出し、アプリを見ていないときだけ通知でも知らせます
- **連携 AI の結果**：ChatGPT・Claude・Gemini・Perplexity アプリの通知（タスクの結果など）を保管し、会話で聞くとそこから答えます
- **外部サービス**：Google（Gmail・カレンダー・連絡先）と Office365（Outlook・予定表・連絡先・To Do）。メールの参照と下書き作成、予定・連絡先・タスクの参照と作成ができます（送信・削除はしません）
- **自宅・勤務地**：登録すると、最寄り駅を近くの駅（HeartRails Express・OpenStreetMap の駅データ）から選べ、場所を言わずに天気などを聞いたときは自宅と勤務地の両方について答えます
- **通勤**：自宅・職場の最寄り駅と乗換駅を登録すると、駅に近づいたとき（300m）に、乗れる列車と運行情報から最適なルート・乗換駅と到着時刻・ゴールの到着時刻を案内します。自宅・職場の駅では行き先を確認します
- **ブラウザ操作**：アプリ内ブラウザで、指示した Web での作業を代行します。購入・予約・送信などの確定前には必ず確認し、アカウントの新規作成はしません。ログイン情報は暗号化して保存したものをアプリが入力し（AI にはパスワードを見せません）、カード情報は入力しません
- **音声**：入力は Android 標準の音声認識か OpenAI の文字起こし。読み上げは Android 標準か OpenAI TTS

**設定・その他**

- **AI の使用量**：機能ごと・モデルごとのトークン数と回数を、今日（1 時間ごと）・7 日（6 時間ごと）・30 日（1 日ごと）のグラフで確認できます（記録は端末内だけ）
- **バックアップと移行**：設定・キャラクターを書き出して、ほかの端末で読み込めます（AES-256-GCM＋Argon2id で暗号化可。API キー・パスワードは選んだときだけ含めます）
- **見た目**：VS Code の配色テーマ（Open VSX から検索、または .vsix / .json を取り込み）とフォント（TTF / OTF / TTC）

## インストール

1. [Releases](https://github.com/sylphs74/PocketSecretary/releases) から `PocketSecretary-<版>.apk` をダウンロードします
   - 「Latest」が正式版、「Pre-release」は `main` の最新を自動でビルドした開発版です
2. 端末で APK を開いてインストールします（初回は「この提供元のアプリを許可」を求められます）
3. 更新は新しい APK を上から入れるだけです（設定とキャラクターは残ります）

> 自分でビルドした APK と Releases の APK は署名が違うため、上書きできません。切り替えるときは「バックアップ」で書き出してから入れ直してください。

## 初期設定

1. アプリを開き、「権限」で必要なものを許可します（[権限と使い道](#権限と使い道)）。最低限は **他のアプリの上に重ねて表示** と **通知** です
2. 「AI」で使う AI と API キーを設定します（画像生成には OpenAI か Gemini のキーが必要）
3. 「ポケットセクレタリー」→「画像から作る」で画像を選び、「AI で生成」→「全ポーズをまとめて生成」
4. ホームで「常駐開始」。ウィジェットはホーム画面の長押し →「ウィジェット」から追加します

最初のキャラクターの名前は「Secretary」です。設定で自由に変えられます。

## 権限と使い道

どの権限も、許可しなければその機能が使えないだけで、ほかの機能はそのまま動きます。

| 権限 | 使い道 |
|---|---|
| 他のアプリの上に重ねて表示 | ポケットセクレタリーをほかのアプリの上に表示する |
| 通知 | 定期実行の結果・通勤の案内・常駐中の表示 |
| 使用状況へのアクセス | 前面のアプリの種類（SNS・仕事など）に合わせてポーズを変える |
| 通知へのアクセス | 届いた通知の要約・報告、連携 AI アプリの結果の保管 |
| マイク | 音声入力（話しかけているときだけ） |
| 位置情報（常に許可） | 通勤：登録した駅に近づいたことを検知する（ジオフェンス）。通勤を使わなければ不要 |
| カレンダー・連絡先 | Google の予定・連絡先（端末の同期を通して参照・作成） |
| アラーム・正確なアラーム | 端末操作のアラーム、定期実行を時刻どおりに動かす |
| 起動時の実行 | 再起動後に常駐と定期実行を再開する |
| ユーザー補助（任意） | 文字入力中の入力欄と、分割画面・ポップアップ表示のウィンドウの **位置（画面上の座標）だけ** を調べる。入力した文字や画面の内容は読み取らず、操作の代行もしません |

## 外部サービスの準備

### Google（Gmail・カレンダー・連絡先）

Google Cloud コンソールでの登録は不要です。

1. **予定・連絡先**：端末の「設定 → アカウント」に Google アカウントを追加し、カレンダーと連絡先の同期を ON にします。アプリの「外部サービス連携」で Google の「端末の予定・連絡先を使う」を押して許可します
2. **メール**：Google アカウントで 2 段階認証プロセスを ON にし、「セキュリティ → 2 段階認証プロセス → アプリ パスワード」で 16 文字のパスワードを作ります。アプリの Google の設定に Gmail のアドレスとアプリ パスワードを入れて「接続確認」を押します（Gmail の設定で IMAP が有効になっている必要があります）

予定・連絡先は端末の同期を通して Google に反映されます。メールは下書きの作成までで、送信はしません。Google ToDo リストには対応していません。

### Office365（Outlook・予定表・連絡先・To Do）

1. [Microsoft Entra 管理センター](https://entra.microsoft.com/) の「アプリの登録 → 新規登録」を開きます
2. サポートされているアカウントの種類は「任意の組織ディレクトリ内のアカウントと個人の Microsoft アカウント」（組織だけで使うなら組織のみでも可）
3. 「認証 → プラットフォームを追加 → モバイル アプリケーションとデスクトップ アプリケーション」で、カスタムのリダイレクト URI に **`io.github.sylphs74.pocketsecretary://oauth2redirect`** を追加します
4. 「概要」の **アプリケーション (クライアント) ID** を、アプリの Office365 の設定に入れて「ログイン」を押します（組織のアカウントでは管理者の同意が必要な場合があります）

### 通勤（任意）

AI の Web 検索だけでも使えます。[公共交通オープンデータセンター](https://developer.odpt.org/) で無料の開発者登録をしてキーを入れると、対応している鉄道会社の時刻表と運行情報も合わせて使います。乗換案内のリンクは Yahoo!乗換案内かジョルダンのどちらかに固定できます。

## 拡張（コネクター）

アプリを作り直さずに、接続先を JSON の定義ファイルで追加できます。

| 種類 | 仕様 | 例 |
|---|---|---|
| AI の接続先 | [docs/AI_CONNECTOR_SPEC.md](docs/AI_CONNECTOR_SPEC.md) | OpenRouter・社内ゲートウェイ・独自 API（仕様の中に例あり） |
| 外部サービス連携 | [docs/CONNECTOR_SPEC.md](docs/CONNECTOR_SPEC.md) | [docs/examples/](docs/examples/) |

外部サービス連携は、MCP マーケットプレース（MCP Registry）からの MCP サーバーの追加にも対応しています。どのコネクターも入力後に「接続確認」で OK / NG を確かめられます。

## データの扱い

- 開発者が運営するサーバーはありません。データは端末の中と、利用者が設定した接続先（AI・Google・Office365・MCP サーバーなど）の間だけでやり取りします
- API キー・パスワードは Android Keystore の鍵で暗号化して端末内に保存します

詳しくは [docs/PRIVACY.md](docs/PRIVACY.md) を見てください。

## 補足

- CPU 使用率は Android の制限で一般アプリから取得できないため、負荷の目安には発熱の余裕度（Thermal Headroom）と電池温度を使います
- 各社のモデル名は変わることがあるため、AI 設定の一覧ボタンから選び直せます
- AI の利用料（API の従量課金）は、各社のアカウントに直接かかります

## ビルド

```sh
./gradlew assembleRelease
```

JDK 17 と Android SDK（platform 36）が必要です。`main` への push で GitHub Actions が APK をビルドして pre-release として公開し、`v*` タグを付けると正式リリースになります。署名鍵を使う場合は Secrets に `SIGNING_KEYSTORE_B64` / `SIGNING_KEYSTORE_PASSWORD` / `SIGNING_KEY_ALIAS` / `SIGNING_KEY_PASSWORD` を設定してください（未設定ならデバッグ鍵で署名）。

変更履歴は [CHANGELOG.md](CHANGELOG.md) にあります。

## ライセンス

このリポジトリのソースコードと文書は、[CC0 1.0 Universal](LICENSE) でパブリックドメインに提供します。著作権を放棄しているので、商用・改変・再配布を含め、許可も表示もなしで自由に使えます。権利を放棄できない国や地域では、CC0 の定めにより、同じ範囲で無条件に利用を許諾します。

ただし、次のものはそれぞれの権利者のライセンスに従います。

- Gradle Wrapper（`gradlew`・`gradle/wrapper/`）：Apache License 2.0
- ビルド時に取り込むライブラリ（AndroidX・Jetpack Compose・OkHttp・Filament など）：それぞれのライセンス
- 利用者が取り込む画像・3D モデル・AI の出力：それぞれの作者・提供元の条件
