# PocketSecretary 連携仕様（pocketsecretary-connector/1）

ポケットセクレタリーから外部サービスを使うための連携は、次の 3 種類で追加できます。どれも同じ形（連携 → 操作 → 引数）で AI から呼ばれます。

| 種類 | 追加方法 | 向いているもの |
|---|---|---|
| 標準の連携 | 最初から入っている（Google・Office365） | メール・予定・連絡先・タスク |
| 連携仕様（この文書） | JSON ファイルか URL を「外部サービス連携 → 仕様ファイルを追加」 | REST API を持つサービス |
| MCP サーバー | マーケットプレース（MCP Registry）から選ぶ／URL を入力 | すでに MCP サーバーがあるサービス |

連携仕様は誰でも作って配布できます。1 つの JSON ファイルに、接続先・認証・操作の一覧を書きます。

## 最小の例

```json
{
  "spec": "pocketsecretary-connector/1",
  "id": "open-meteo",
  "name": "天気予報（Open-Meteo）",
  "description": "緯度・経度を指定して 7 日間の天気予報を取得します",
  "baseUrl": "https://api.open-meteo.com",
  "auth": { "type": "none" },
  "operations": [
    {
      "id": "forecast",
      "description": "指定した地点の 7 日間の天気予報",
      "method": "GET",
      "path": "/v1/forecast",
      "params": {
        "latitude": { "type": "number", "description": "緯度", "required": true },
        "longitude": { "type": "number", "description": "経度", "required": true }
      },
      "query": { "latitude": "{latitude}", "longitude": "{longitude}", "daily": "temperature_2m_max", "timezone": "auto" },
      "result": { "select": "daily", "maxChars": 3000 }
    }
  ]
}
```

完全な例は [examples/open-meteo.json](examples/open-meteo.json)（そのまま動きます）と [examples/api-key-sample.json](examples/api-key-sample.json)（書き方の見本）にあります。

## 全体の項目

| 項目 | 必須 | 内容 |
|---|---|---|
| `spec` | ○ | 必ず `"pocketsecretary-connector/1"` |
| `id` | ○ | 半角英小文字・数字・`-` `_` で 2〜40 文字。`google` と `office365` は使えません。同じ id を追加すると置き換えます |
| `name` | | 画面と AI に見せる名前 |
| `description` | | 何ができる連携か（AI が使い分けの判断に使います） |
| `baseUrl` | ○ | API の基準の URL（`https://…`） |
| `auth` | | 認証（下記）。省略すると認証なし |
| `settings` | | 利用者が設定画面で入力する値（API キーなど） |
| `headers` | | すべての操作に付けるヘッダー |
| `operations` | ○ | 操作の一覧（1 つ以上） |

## 認証（auth）

| type | 書き方 | 内容 |
|---|---|---|
| `none` | `{ "type": "none" }` | 認証なし |
| `api_key` | `{ "type": "api_key", "in": "header", "name": "X-API-Key", "setting": "apiKey", "prefix": "" }` | 設定 `apiKey` の値をヘッダー（`in: "query"` ならクエリ）に入れる |
| `bearer` | `{ "type": "bearer", "setting": "token" }` | 設定 `token` を `Authorization: Bearer …` で送る |
| `oauth2` | 下記 | OAuth 2.0 認可コード＋PKCE（公開クライアント） |

```json
"auth": {
  "type": "oauth2",
  "authorizeUrl": "https://example.com/oauth/authorize",
  "tokenUrl": "https://example.com/oauth/token",
  "scopes": ["read", "write"],
  "clientIdSetting": "clientId",
  "clientSecretSetting": "clientSecret",
  "extraParams": { "prompt": "consent" }
},
"settings": [
  { "key": "clientId", "label": "クライアント ID" },
  { "key": "clientSecret", "label": "クライアントシークレット（不要なら空欄）", "secret": true, "optional": true }
]
```

サービス側には、リダイレクト URI として **`io.github.sylphs74.pocketsecretary://oauth2redirect`** を登録してください。トークンは端末内で暗号化して保存し、期限が近づくとリフレッシュトークンで自動更新します。

## 設定（settings）

```json
"settings": [
  { "key": "apiKey", "label": "API キー", "secret": true, "hint": "管理画面で発行したキー" },
  { "key": "workspace", "label": "ワークスペース名", "optional": true }
]
```

- `secret: true` は入力欄で伏せ字になります（保存はどれも暗号化されます）
- `optional: true` でなければ、未入力のあいだ「設定してください」と表示され、AI からは使われません
- 設定の値は、テンプレートの `{key}` でも使えます

## 操作（operations）

| 項目 | 内容 |
|---|---|
| `id` | 操作の名前（AI が呼ぶ名前） |
| `description` | 何をする操作か。**AI はこれを読んで使うかを決めます**ので、具体的に書いてください |
| `method` | `GET` / `POST` / `PUT` / `PATCH`。**`DELETE`（削除）は扱いません** |
| `path` | `baseUrl` に続くパス。`{name}` は URL エンコードして埋め込みます（例: `/v1/items/{id}`） |
| `params` | AI が渡す引数。`{ "名前": { "type": "string", "description": "…", "required": true } }` |
| `query` | クエリ文字列。値が空になった項目は送りません |
| `headers` | この操作だけに付けるヘッダー |
| `body` | 送る本文（JSON）。下記のテンプレートが使えます |
| `contentType` | 本文の種類（既定 `application/json; charset=utf-8`） |
| `result` | 結果の絞り込み（下記） |

`GET` 以外の操作は「作成」として扱われ、設定画面の操作一覧に「（作成）」と表示されます。

### テンプレート

文字列の中の `{名前}` は、次の順に探した値に置き換わります。

1. AI が渡した引数（`params` に書いたもの）
2. 利用者の設定（`settings` の key）
3. 組み込みの値: `{today}`（今日の日付 `YYYY-MM-DD`）、`{now}`（現在日時、タイムゾーン付き）

`{名前|既定値}` と書くと、値が無いときに既定値を使います（`{limit|10}`）。

`body` の中で、値が `"{名前}"` だけの項目は、引数の型（数値・真偽値・配列・オブジェクト）を保ったまま入ります。値が無ければ、その項目ごと省きます。

```json
"body": { "title": "{title}", "count": "{count|1}", "tags": "{tags}", "note": "作成: {today}" }
```

### 結果（result）

API の応答をそのまま AI に渡すと長すぎることがあるので、必要な部分に絞れます。

```json
"result": { "select": "data.items", "fields": ["id", "title", "updated_at"], "maxChars": 3000 }
```

- `select`: たどる場所（`.` 区切り。配列は番号 `items.0`）
- `fields`: 残す項目（配列なら各要素に適用）
- `maxChars`: 最大文字数（既定 4000。超えた分は省略）

## AI からの呼ばれ方

追加して有効にした連携は、会話や定期実行のときに AI に一覧で渡されます。AI は返答の中に次のように書いて呼び出し、結果を受け取ってから答えます（1 回の返答で複数呼べます。連続で最大 6 往復）。

```
<<ACTION {"type":"tool","connector":"open-meteo","op":"forecast","args":{"latitude":35.68,"longitude":139.76}}>>
```

## 標準の連携（Google・Office365）の操作

両方とも同じ操作名・引数です（削除の操作はありません。メールは下書きまでで送信しません）。

| 操作 | 内容 |
|---|---|
| `mail_search(query?, max?)` | メールを新しい順に検索 |
| `mail_read(id)` | メールの本文を読む |
| `mail_draft(to?, subject?, body, cc?)` | 下書きを作る |
| `calendar_list(from?, to?, query?)` | 予定を見る（既定は今日から 7 日） |
| `calendar_create(title, start, end?, location?, description?, all_day?)` | 予定を登録 |
| `contacts_search(query)` | 連絡先を探す |
| `contacts_create(name, email?, phone?, company?, note?)` | 連絡先を登録 |
| `tasks_list(include_completed?)` | タスクの一覧 |
| `tasks_create(title, notes?, due?)` | タスクを追加 |

## MCP サーバー

- 対応しているのはインターネット経由の **Streamable HTTP** のサーバーです（端末の中で動かす stdio 型は使えません）
- 「マーケットプレースから MCP を追加」で、公式の MCP Registry（`https://registry.modelcontextprotocol.io`）を検索して追加できます。同じ API（`/v0/servers`）を持つマーケットプレースも追加できます
- 認証は、固定のヘッダー（`Authorization: Bearer …` など）か、MCP 標準の OAuth（認可サーバーの自動検出・クライアントの自動登録）に対応しています。OAuth が必要なサーバーは、追加後に「ログイン」を押してください
