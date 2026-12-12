# OpenResearch Local Bridge (`DESKTOP-RYZEN7` + Cloudflare Tunnel / Access)

`DESKTOP-RYZEN7` 上でローカル稼働している OpenResearch (`orx up`, 既定 `127.0.0.1:4792` / `4791`) を、
**無認証でネットワークへ直接公開せずに** Cloudflare Tunnel + Cloudflare Access 経由でスマホ（Hermes Mobile の Apps タブ仮置き画面）から使うための軽量ローカルブリッジです。

## 構成

```text
スマホ (Hermes Mobile / Apps -> OpenResearch)
  └─ HTTPS + Cloudflare Access (CF_Authorization Cookie)
       └─ Cloudflare Tunnel (DESKTOP-RYZEN7 上の cloudflared)
            └─ bridge.py (127.0.0.1:4799, Host/Origin 正規化 + SSE/WS 透過)
                 └─ orx up (127.0.0.1:4792 / 4791, ループバック専用)
```

### なぜ `bridge.py` を 1 枚挟むのか
1. `orx up` はログイン機能を持たず、`Host` ヘッダと状態変更時の `Origin` ヘッダを検証します。
2. `bridge.py` は `127.0.0.1:4799` のみで待ち受け、Cloudflare 側から届いたリクエストの
   - `Host` / `Origin` / `Referer` を `127.0.0.1:<orx_port>` へ正規化
   - `CF-Access-*` / `X-Forwarded-*` ヘッダと `CF_Authorization` Cookie を除去（エッジ認証情報を `orx` へ渡さない）
   - SSE (`text/event-stream`) の無バッファ転送と WebSocket (`101 Switching Protocols`) の双方向リレー
   - ループバック絶対 URL リダイレクト (`Location: http://127.0.0.1:4792/...`) の相対パス化
   を行います。

## 1. ローカルブリッジのテストと起動

Python 3 標準ライブラリのみで動作します（追加パッケージ不要）。

```powershell
cd E:\OSHIIRE\software\Hermes\hermes-mobile\server\openresearch_bridge
python -m unittest discover -s tests -v
```

手動起動テスト:

```powershell
.\Start-OpenResearchBridge.ps1
```

起動中、`http://127.0.0.1:4799/_bridge/health` で `orx up` への疎通を確認できます（`upstream_port` が `4792` 等になっていれば OK）。

## 2. `DESKTOP-RYZEN7` 側の Cloudflare Tunnel + Access 設定

※ 外部サービス設定や Windows 常駐サービス登録は、利用者が明示的に実施してください。

1. **Cloudflare Zero Trust → Networks → Tunnels** で `DESKTOP-RYZEN7` 用の Named Tunnel を作成します。
2. **Public Hostname** を追加します:
   - Subdomain / Domain: 例 `openresearch.<your-domain>`
   - Service Type: `HTTP`
   - URL: `127.0.0.1:4799`
3. **Cloudflare Zero Trust → Access → Applications** で Self-hosted Application を作成します:
   - Application domain: `openresearch.<your-domain>`
   - Session Duration: 例 `7 days` または `30 days`
   - Policy: 自分のメールアドレスのみ Allow（**Email One-Time PIN** 推奨。Google ログインは Android WebView の User-Agent 制限で弾かれる場合があります）
4. `DESKTOP-RYZEN7` に `cloudflared` を導入し、作成したトンネルを起動（必要に応じて Windows サービス / タスクスケジューラへ登録）します。

## 3. OpenResearch の起動ポートについて

- OpenResearch デスクトップランチャーは既定で `127.0.0.1:4792` を使います（CLI `orx up` 既定は `4791`）。
- `bridge.py` は既定で `4792` → `4791` の順にローカル接続を試みます。
- すでに別のプロセスで `4792` が塞がっていてランダムポートになってしまった場合は、OpenResearch を再起動して `4792` で立ち上げるか、`--upstream-ports <PORT>` を指定してください。

## 4. Hermes Mobile からの接続

1. Hermes Mobile の **Apps** タブ → **OpenResearch** を開きます。
2. 接続先 URL に `https://openresearch.<your-domain>` を保存して接続します。
3. 初回のみ Cloudflare Access のログイン画面が開くので、One-Time PIN 等でログインすると `CF_Authorization` Cookie が保存され、そのまま OpenResearch が使えます。
4. `DESKTOP-RYZEN7` がスリープ中で接続できない場合は、画面内の「PC電源を開く」から Wake できます。

## 5. OpenResearch `v0.2.32` Antigravity デッドロック自動回避（Issue #1300）

- Windows 版 `orx 0.2.32` では、Google Antigravity（Gemini）起動前に実行される `git.exe ls-files --error-unmatch .agents/hooks.json` がデッドロックして `agy.exe acp` が起動できない不具合（`alphaXiv/OpenResearch` #1300）があります。
- `bridge.py` は Windows 上で既定有効のウォッチャー（`orx_watchdog.py`）を同梱しており、`orx.exe` の子プロセスとして **5秒以上** 固まった `git.exe ls-files --error-unmatch .agents/hooks.json` だけを自動終了（終了コード `1`）して Antigravity 起動を復旧します。
- 状態は `http://127.0.0.1:4799/_bridge/health` の `antigravity_watchdog` で確認でき、OpenResearch 本体で修正された後は `--disable-orx-watchdog` で無効化できます。

