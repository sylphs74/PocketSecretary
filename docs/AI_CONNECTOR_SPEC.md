# AI 接続コネクター仕様（pocketsecretary.ai-connector/1）

ポケットセクレタリーの「AI の接続先」は、この仕様に沿った **定義ファイル（JSON）** で決まります。
仕様に沿ってファイルを書けば、アプリを作り直さずに独自の接続先を追加できます。

- 定義ファイルは宣言型です。**コードは読み込まず**、この仕様で決めた項目（URL・認証・送る形・返答の取り出し方）だけを読みます。
- アプリに同梱の標準コネクター（OpenAI・Claude・Gemini・Perplexity・OpenAI 互換）も、同じ形式のファイルです。

## 置き場所と読み込み

| 項目 | 内容 |
|---|---|
| フォルダー | アプリ専用フォルダー `Android/data/<パッケージ名>/files/ai-connectors/` |
| ファイル | `*.json`（UTF-8、256KB まで）。ファイル名は自由（取り込むと `<id>.json` で保存） |
| 読み込むとき | アプリの起動時と、「設定 → AI 接続コネクター」を開いたとき・「読み直す」を押したとき |
| 取り込み | 「設定 → AI 接続コネクター → ファイルを取り込む」。仕様に合わないファイルは取り込まず、理由を表示 |
| 標準のコネクター | 初回にフォルダーへ書き出す。同じ `id` のファイルを書き換えればそちらが使われる。「元に戻す」で同梱の内容に戻る |

同じ `id` のファイルが 2 つあると、後のファイルは読み込まれません（理由は画面に出ます）。

## 項目

```text
{
  "spec": "pocketsecretary.ai-connector/1",   // 必須。この仕様の版
  "id": "my-llm",                        // 必須。英小文字・数字・- _ の 2〜40 文字。キャラクターの設定はこの id で覚える
  "version": 1,                          // 任意。定義の版（整数）
  "name": "My LLM",                      // 必須。画面に出す名前
  "description": "…",                    // 任意。画面に出す説明
  "protocol": "openai-chat",             // 必須。送受信の方式（下の表）
  "baseUrl": "https://api.example.com/v1", // 必須（litert-lm 以外）。http(s):// で始める。末尾の / は不要
  "baseUrlEditable": false,              // 任意。true なら利用者が設定画面でベース URL を変えられる（LAN 内の LLM など）
  "auth": {                              // 任意（省略時は bearer）
    "type": "bearer",                    // bearer / header / query / none
    "name": "Authorization",             // header・query のときの名前
    "prefix": "",                        // header のとき、キーの前に付ける文字
    "required": true,                    // キーが無いと送らない（none 以外の既定は true）
    "hint": "sk-...",                    // 設定画面に出すキーの例
    "url": "https://…"                   // キーを作るページ
  },
  "headers": { "x-version": "2025-01-01" }, // 任意。毎回付けるヘッダー
  "keyId": "my-llm",                     // 任意（既定は id）。同じ keyId のコネクターは API キーを共有する
  "models": {
    "default": "model-a",                // 既定のモデル（キャラクターでモデル欄が空のとき）
    "suggestions": ["model-a", "model-b"], // 設定画面に出す例
    "list": true                         // API からモデルの一覧を取れる（template は false）
  },
  "capabilities": ["vision"],            // 任意。vision（画像を読める）/ web_search（AI 側で Web 検索して答える）/ streaming（少しずつ表示）
  "maxTokensParam": "max_tokens",        // 任意（openai-chat）。最大の長さを送る項目名。空なら送らない
  "extraBody": { "temperature": 0.7 },   // 任意。送る JSON に足す項目（同じ名前があればアプリの値が優先）
  "template": { … }                      // protocol が template のときだけ必須（下の「テンプレート方式」）
}
```

※ 上の `//` はこの説明のためのものです。実際のファイルには書けません（JSON のため）。

### protocol（送受信の方式）

| 値 | 方式 | 会話の履歴 | 使える capabilities |
|---|---|---|---|
| `openai-responses` | OpenAI Responses API ＋ Conversations API（`POST {baseUrl}/responses`・`/conversations`） | AI 側に保存 | vision・web_search・streaming |
| `openai-chat` | OpenAI 互換 Chat Completions（`POST {baseUrl}/chat/completions`）。OpenRouter・Groq・DeepSeek・Ollama・LM Studio など | 端末内（暗号化） | vision・web_search |
| `anthropic-messages` | Anthropic Messages API（`POST {baseUrl}/messages`） | 端末内（暗号化） | vision |
| `gemini-generate` | Google Gemini（`POST {baseUrl}/models/{model}:generateContent`） | 端末内（暗号化） | vision |
| `perplexity-agent` | Perplexity Agent API（`POST {baseUrl}/agent`） | 端末内（暗号化） | web_search |
| `template` | 送る形と返答の取り出し方をファイルに書く（任意の JSON の API） | 端末内（暗号化） | vision（画像は送らない）・web_search |
| `litert-lm` | 端末内 LLM（LiteRT-LM の `.litertlm` モデル）。通信しない。`baseUrl` は不要、`auth.type` は `none`、モデルは取り込んだファイル名 | 端末内（暗号化） | なし |

- `streaming` は `openai-responses` のときだけ使えます。
- 文のやりとりと、返答の中の道具（スマホの操作・外部サービス連携など）は、どの方式でも使えます。
- 失敗しても、ほかの接続先へ勝手に切り替えることはありません。

### auth（API キーの渡し方）

| type | 送り方 |
|---|---|
| `bearer` | `Authorization: Bearer <キー>` |
| `header` | `<name>: <prefix><キー>` |
| `query` | URL に `?<name>=<キー>`（`template` のときだけ） |
| `none` | キーを送らない |

API キーは端末内で暗号化して保存します。キャラクターごとに別のキーも設定できます。

## テンプレート方式（protocol: template）

```text
"template": {
  "method": "POST",                      // 既定は POST
  "path": "/chat",                       // baseUrl のあとに付ける
  "body": { … },                         // 送る JSON。下の置き換えを使える
  "message": { "role": "{{role}}", "content": "{{text}}" }, // 1 発言の形（既定はこの形）
  "roles": { "assistant": "bot" },       // 役割の名前の置き換え（user / assistant / system）
  "systemAsMessage": false,              // true ならシステムの指示を発言の先頭に入れる
  "response": {
    "text": "choices.0.message.content", // 必須。返答の文の場所
    "sources": { "path": "citations", "url": "url", "title": "title" }, // 任意。出典の一覧の場所
    "error": "error.message"             // 任意。失敗したときの説明の場所
  }
}
```

### 置き換え

| 書き方 | 置き換わるもの |
|---|---|
| `"{{model}}"` | モデル名 |
| `"{{system}}"` | システムの指示（キャラクターの人格・現在日時など）。空なら、その項目ごと送らない |
| `"{{messages}}"` | 会話の発言の配列（`message` の形を並べたもの） |
| `"{{maxTokens}}"` | 最大の長さ（数） |
| `"{{prompt}}"` | 最後のユーザーの発言（会話の形を持たない API 用） |
| `{{role}}`・`{{text}}` | `message` の中で、役割と発言の文 |

文字列全体が `"{{名前}}"` のときは、値そのもの（配列・数）に置き換えます。文字列の途中にあるときは、文字として埋め込みます。

### 場所の書き方

`.` で区切った道筋です。数字は配列の何番目か（0 から）を表します。例：`choices.0.message.content`。
取り出した値が配列なら、中の文（または `{ "text": … }` の text）をつなげます。

## 例

### OpenAI 互換の API（OpenRouter）

```json
{
  "spec": "pocketsecretary.ai-connector/1",
  "id": "openrouter",
  "name": "OpenRouter",
  "description": "いろいろな会社のモデルを 1 つのキーで使えます",
  "protocol": "openai-chat",
  "baseUrl": "https://openrouter.ai/api/v1",
  "auth": { "type": "bearer", "hint": "sk-or-...", "url": "https://openrouter.ai/keys" },
  "headers": { "X-Title": "PocketSecretary" },
  "maxTokensParam": "max_tokens",
  "models": { "default": "openai/gpt-5.4-mini", "suggestions": ["openai/gpt-5.4-mini", "anthropic/claude-sonnet-5-5"], "list": true },
  "capabilities": ["vision"]
}
```

### 社内の Anthropic 互換ゲートウェイ

```json
{
  "spec": "pocketsecretary.ai-connector/1",
  "id": "corp-claude",
  "name": "社内 Claude ゲートウェイ",
  "protocol": "anthropic-messages",
  "baseUrl": "https://ai-gateway.example.com/anthropic/v1",
  "baseUrlEditable": true,
  "auth": { "type": "header", "name": "x-api-key" },
  "headers": { "anthropic-version": "2023-06-01" },
  "models": { "default": "claude-sonnet-5-5", "list": false },
  "capabilities": ["vision"]
}
```

### 独自の API（テンプレート方式）

```json
{
  "spec": "pocketsecretary.ai-connector/1",
  "id": "my-llm",
  "name": "My LLM",
  "protocol": "template",
  "baseUrl": "https://llm.example.com/api",
  "auth": { "type": "header", "name": "X-Api-Key" },
  "models": { "default": "base-1", "suggestions": ["base-1", "large-1"], "list": false },
  "template": {
    "path": "/v2/chat",
    "body": { "model": "{{model}}", "instruction": "{{system}}", "history": "{{messages}}", "limit": "{{maxTokens}}" },
    "message": { "speaker": "{{role}}", "utterance": "{{text}}" },
    "roles": { "assistant": "bot" },
    "response": {
      "text": "output.text",
      "sources": { "path": "output.references", "url": "href", "title": "label" },
      "error": "error.detail"
    }
  }
}
```

## 安全のための決まり

- 定義ファイルからコードは実行しません。URL・ヘッダー・送る JSON・返答の場所だけを使います。
- API キーは定義ファイルに書かず、アプリの設定画面で入力します（端末内で暗号化して保存）。
- 送る先は定義ファイルの `baseUrl` だけです。信頼できる提供元のファイルだけを取り込んでください。
