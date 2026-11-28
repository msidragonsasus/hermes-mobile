# hermes_calendar プラグイン

スマホが未接続でも、Hermes エージェントと Hermes Mobile の両方から同じ個人予定・勤務シフトを管理するためのサーバープラグインおよび CLI です。

## 構成

- `calendar_store.py`: Python 標準ライブラリのみで動作する SQLite ストアと CLI（`MIGRATION.md` のコマンドと完全互換）
- `SKILL.md`: エージェントが CLI / ツールを使うための手順
- `calendar_core/api.py`: 認証済み Dashboard API（`/api/plugins/hermes_calendar`）
- `calendar_core/agent_tools.py`: Hermes ネイティブツール（`calendar_month` / `calendar_add` / `calendar_edit` / `calendar_delete`）
- `dashboard/manifest.json`・`dashboard/plugin_api.py`: Dashboard プラグイン定義

## 保存先

- 既定ではプロファイルホーム配下の `calendar/personal.sqlite3`（既定プロファイルでは `~/.hermes/calendar/personal.sqlite3`）を使います。
- 環境変数 `HERMES_CALENDAR_DB` が設定されている場合はそちらを優先します。

## 給与集計ルール

- 時刻は日本時間（`YYYY-MM-DDTHH:MM`）。
- シフト1件の概算給与は `((終了 - 開始) - 休憩分数) * 時給 // 60`（円未満切り捨て）。
- 月またぎの夜勤シフトは**両月の予定一覧**に含まれ、月間サマリ（実働時間・概算給与）は**開始日の月（`start[:7]`）**に計上します。

## 導入

1. このフォルダを対象の Hermes の `plugins/hermes_calendar` に配置する。
2. 既存設定を保持して `plugins.enabled` に `hermes_calendar` を追加する。
3. スキル経由でも使う場合は `calendar_store.py` と `SKILL.md` を同じスキルディレクトリに配置する。

## HTTP API

認証済み Dashboard の `/api/plugins/hermes_calendar` に以下を提供します（`profile` クエリ対応）。

- `GET /month?month=YYYY-MM` — 月間の予定・シフト一覧と月間サマリ（開始日基準）
- `POST /entries` — 予定・シフトの追加（ID 省略時は自動採番、ID 指定時は同一内容でべき等）
- `PUT /entries/{id}` — 予定・シフトの全項目更新
- `DELETE /entries/{id}` — 予定・シフトの削除

## テスト

```powershell
$env:PYTHONPATH = (Join-Path (Get-Location) 'server/hermes_calendar')
python -m unittest discover -s server/hermes_calendar/tests -v
```
