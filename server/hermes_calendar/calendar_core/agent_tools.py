"""Native Hermes agent tools sharing the same SQLite calendar DB as Mobile."""

from __future__ import annotations

import json
import sqlite3

from calendar_store import CalendarError, CalendarStore


class CalendarTools:
    def __init__(self, home=None, db_path=None):
        self.store = CalendarStore(db_path=db_path, home=home)

    def call(self, name: str, args: dict | None) -> dict:
        payload = args or {}
        try:
            if name == "calendar_month":
                return self.store.month_payload(payload.get("month"))
            if name == "calendar_add":
                entry = self.store.add(
                    entry_id=payload.get("id"),
                    kind=payload.get("kind"),
                    title=payload.get("title"),
                    start=payload.get("start"),
                    end=payload.get("end"),
                    break_minutes=payload.get("break_minutes", 0),
                    hourly_yen=payload.get("hourly_yen"),
                    workplace_id=payload.get("workplace_id"),
                    transport_yen=payload.get("transport_yen"),
                    note=payload.get("note"),
                    url=payload.get("url"),
                )
                return {"entry": entry}
            if name == "calendar_edit":
                entry = self.store.edit(
                    entry_id=payload.get("id"),
                    kind=payload.get("kind"),
                    title=payload.get("title"),
                    start=payload.get("start"),
                    end=payload.get("end"),
                    break_minutes=payload.get("break_minutes", 0),
                    hourly_yen=payload.get("hourly_yen"),
                    workplace_id=payload.get("workplace_id"),
                    transport_yen=payload.get("transport_yen"),
                    note=payload.get("note"),
                    url=payload.get("url"),
                )
                return {"entry": entry}
            if name == "calendar_delete":
                return self.store.delete(payload.get("id"))
            if name == "calendar_payroll":
                return self.store.payroll_payload(
                    month_value=payload.get("month"),
                    year_value=payload.get("year"),
                    mode=payload.get("mode", "calendar"),
                )
            raise CalendarError("unknown_calendar_tool", "未知のカレンダーツールです", 400)
        except CalendarError as error:
            return {"error": error.code, "message": error.message}
        except (sqlite3.Error, OSError):
            return {"error": "storage_unavailable", "message": "カレンダーDBへアクセスできません"}


def register_tools(ctx):
    from hermes_constants import get_hermes_home

    home = get_hermes_home()
    tools = CalendarTools(home=home)
    definitions = [
        (
            "calendar_month",
            "指定月（YYYY-MM、省略時は今月・日本時間）の個人予定・勤務シフト・重要締切一覧と月間概算給与サマリ（開始日基準）を読む。",
            {
                "month": {"type": "string", "description": "対象月 (YYYY-MM)。省略時は日本時間の今月"},
            },
            [],
        ),
        (
            "calendar_add",
            "個人予定・勤務シフト・重要締切を追加する。同じIDで同じ内容の再試行はべき等。",
            {
                "id": {"type": "string", "description": "固有ID。リトライ時は同じIDを再利用する"},
                "kind": {"type": "string", "enum": ["shift", "event", "deadline"]},
                "title": {"type": "string", "description": "件名・勤務先名"},
                "start": {"type": "string", "description": "開始日時 (日本時間 YYYY-MM-DDTHH:MM)"},
                "end": {"type": "string", "description": "終了日時 (日本時間 YYYY-MM-DDTHH:MM)"},
                "break_minutes": {"type": "integer", "minimum": 0, "description": "休憩分数（shift専用）"},
                "hourly_yen": {"type": "integer", "minimum": 0, "description": "時給円（shift専用・任意）"},
                "workplace_id": {"type": "string", "description": "勤務先プリセットID（shift専用・任意）"},
                "transport_yen": {"type": "integer", "minimum": 0, "description": "交通費円（shift専用・任意）"},
                "note": {"type": "string", "description": "メモ（任意）"},
                "url": {"type": "string", "description": "関連URL（任意）"},
            },
            ["id", "kind", "title", "start", "end"],
        ),
        (
            "calendar_edit",
            "既存の予定・勤務シフト・締切をID指定で更新する。",
            {
                "id": {"type": "string"},
                "kind": {"type": "string", "enum": ["shift", "event", "deadline"]},
                "title": {"type": "string"},
                "start": {"type": "string", "description": "開始日時 (日本時間 YYYY-MM-DDTHH:MM)"},
                "end": {"type": "string", "description": "終了日時 (日本時間 YYYY-MM-DDTHH:MM)"},
                "break_minutes": {"type": "integer", "minimum": 0},
                "hourly_yen": {"type": "integer", "minimum": 0},
                "workplace_id": {"type": "string"},
                "transport_yen": {"type": "integer", "minimum": 0},
                "note": {"type": "string"},
                "url": {"type": "string"},
            },
            ["id", "kind", "title", "start", "end"],
        ),
        (
            "calendar_delete",
            "指定IDの予定・勤務シフト・締切を削除する。",
            {
                "id": {"type": "string"},
            },
            ["id"],
        ),
        (
            "calendar_payroll",
            "勤務先別の月次給与見込み（深夜・残業・土日加算・交通費・締め日集計）と年収累計・扶養の壁残額を取得する。",
            {
                "month": {"type": "string", "description": "対象月 (YYYY-MM)。省略時は今月"},
                "year": {"type": "string", "description": "年収集計対象年 (YYYY)。省略時は対象月の年"},
                "mode": {"type": "string", "enum": ["calendar", "cutoff"], "description": "calendar=暦月, cutoff=勤務先締め日基準"},
            },
            [],
        ),
    ]
    for name, description, properties, required in definitions:

        def handler(args, _name=name, **metadata):
            return json.dumps(tools.call(_name, args), ensure_ascii=False)

        ctx.register_tool(
            name=name,
            toolset="hermes_calendar",
            handler=handler,
            schema={
                "name": name,
                "description": description,
                "parameters": {
                    "type": "object",
                    "properties": properties,
                    "required": required,
                    "additionalProperties": False,
                },
            },
        )
