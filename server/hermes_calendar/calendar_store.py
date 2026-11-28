"""Personal Hermes calendar. All times are local Japanese wall times."""

from __future__ import annotations

import argparse
import calendar as pycalendar
from contextlib import contextmanager
import json
import os
import re
import sqlite3
import sys
import uuid
from datetime import datetime, timedelta, timezone
from html import escape
from pathlib import Path

JST = timezone(timedelta(hours=9))
MONTH_PATTERN = re.compile(r"^\d{4}-(0[1-9]|1[0-2])$")
ID_MAX_LENGTH = 128
TITLE_MAX_LENGTH = 200
KINDS = ("shift", "event")


class CalendarError(Exception):
    def __init__(self, code: str, message: str, status: int = 400):
        super().__init__(message)
        self.code = code
        self.message = message
        self.status = status


def timestamp(value: str) -> str:
    if not isinstance(value, str):
        raise ValueError("日時は YYYY-MM-DDTHH:MM 形式で指定してください")
    parsed = datetime.strptime(value, "%Y-%m-%dT%H:%M")
    return parsed.isoformat(timespec="minutes")


def duration(start: str, end: str) -> int:
    return int((datetime.fromisoformat(end) - datetime.fromisoformat(start)).total_seconds() // 60)


def current_jst_month() -> str:
    return datetime.now(JST).strftime("%Y-%m")


def resolve_db_path(home: str | Path | None = None) -> Path:
    override = os.environ.get("HERMES_CALENDAR_DB", "").strip()
    if override:
        return Path(override).expanduser()
    base = Path(home).expanduser() if home is not None else Path("~/.hermes").expanduser()
    return base / "calendar" / "personal.sqlite3"


def _validate_id(entry_id: str) -> str:
    if not isinstance(entry_id, str):
        raise CalendarError("invalid_id", "IDを指定してください", 422)
    cleaned = entry_id.strip()
    if not cleaned or len(cleaned) > ID_MAX_LENGTH:
        raise CalendarError("invalid_id", "IDは1〜128文字で指定してください", 422)
    if any(ord(ch) < 32 or ch in ("/", "\\") for ch in cleaned):
        raise CalendarError("invalid_id", "IDに使用できない文字が含まれています", 422)
    return cleaned


def _validate_month(month_value: str) -> datetime:
    if not isinstance(month_value, str) or not MONTH_PATTERN.fullmatch(month_value):
        raise CalendarError("invalid_month", "月は YYYY-MM 形式で指定してください", 422)
    try:
        return datetime.strptime(month_value, "%Y-%m")
    except ValueError:
        raise CalendarError("invalid_month", "月は YYYY-MM 形式で指定してください", 422) from None


def _validate_entry(
    entry_id: str,
    kind: str,
    title: str,
    start: str,
    end: str,
    break_minutes: int = 0,
    hourly_yen: int | None = None,
) -> tuple[str, str, str, str, str, int, int | None]:
    clean_id = _validate_id(entry_id)
    if kind not in KINDS:
        raise CalendarError("invalid_kind", "種別は shift または event を指定してください", 422)
    if not isinstance(title, str) or not title.strip() or len(title.strip()) > TITLE_MAX_LENGTH:
        raise CalendarError("invalid_title", "件名を1〜200文字で指定してください", 422)
    clean_title = title.strip()
    try:
        clean_start = timestamp(start)
        clean_end = timestamp(end)
    except ValueError:
        raise CalendarError("invalid_timestamp", "開始・終了日時は YYYY-MM-DDTHH:MM 形式で指定してください", 422) from None
    minutes = duration(clean_start, clean_end)
    if minutes <= 0:
        raise CalendarError("invalid_range", "終了日時は開始日時より後を指定してください", 422)
    if isinstance(break_minutes, bool) or not isinstance(break_minutes, int):
        raise CalendarError("invalid_break", "休憩時間は整数で指定してください", 422)
    if hourly_yen is not None and (isinstance(hourly_yen, bool) or not isinstance(hourly_yen, int)):
        raise CalendarError("invalid_hourly_yen", "時給は整数で指定してください", 422)
    if not 0 <= break_minutes <= minutes or (hourly_yen is not None and hourly_yen < 0):
        raise CalendarError("invalid_shift_values", "休憩時間または時給が範囲外です", 422)
    if kind == "event" and (break_minutes or hourly_yen is not None):
        raise CalendarError("shift_only_fields", "休憩と時給はシフト専用です", 422)
    return (clean_id, kind, clean_title, clean_start, clean_end, break_minutes, hourly_yen)


def _format_row(row: sqlite3.Row) -> dict:
    entry = dict(row)
    if entry["kind"] == "shift":
        paid = duration(entry["start"], entry["end"]) - entry["break_minutes"]
        entry["paid_minutes"] = paid
        if entry["hourly_yen"] is not None:
            entry["estimated_yen"] = paid * entry["hourly_yen"] // 60
    return entry


def summarize_month(month_value: str, entries: list[dict]) -> dict:
    """Summarize shifts accounted by their start date (YYYY-MM) and list counts."""
    shift_count = 0
    paid_minutes = 0
    estimated_yen = 0
    unpriced_shift_count = 0
    carry_in_shift_count = 0
    event_count = 0

    for entry in entries:
        if entry["kind"] == "shift":
            if entry["start"][:7] == month_value:
                shift_count += 1
                paid_minutes += entry["paid_minutes"]
                if entry.get("estimated_yen") is not None:
                    estimated_yen += entry["estimated_yen"]
                else:
                    unpriced_shift_count += 1
            else:
                carry_in_shift_count += 1
        else:
            event_count += 1

    return {
        "accounting_rule": "start_date",
        "shift_count": shift_count,
        "paid_minutes": paid_minutes,
        "estimated_yen": estimated_yen,
        "unpriced_shift_count": unpriced_shift_count,
        "carry_in_shift_count": carry_in_shift_count,
        "event_count": event_count,
    }


class CalendarStore:
    def __init__(self, db_path: str | Path | None = None, home: str | Path | None = None):
        self.path = Path(db_path).expanduser() if db_path is not None else resolve_db_path(home)

    @contextmanager
    def _connect(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        db = sqlite3.connect(self.path, timeout=10)
        db.row_factory = sqlite3.Row
        try:
            with db:
                db.execute(
                    """CREATE TABLE IF NOT EXISTS entries (
                        id TEXT PRIMARY KEY, kind TEXT NOT NULL, title TEXT NOT NULL,
                        start TEXT NOT NULL, end TEXT NOT NULL, break_minutes INTEGER NOT NULL,
                        hourly_yen INTEGER)"""
                )
                yield db
        finally:
            db.close()

    def list_month(self, month_value: str) -> list[dict]:
        month = _validate_month(month_value)
        lower = month.strftime("%Y-%m-01T00:00")
        last = pycalendar.monthrange(month.year, month.month)[1]
        upper = month.strftime(f"%Y-%m-{last:02d}T23:59")
        with self._connect() as db:
            rows = db.execute(
                "SELECT * FROM entries WHERE start <= ? AND end > ? ORDER BY start, id",
                (upper, lower),
            )
            return [_format_row(row) for row in rows]

    def month_payload(self, month_value: str | None = None) -> dict:
        target = month_value or current_jst_month()
        entries = self.list_month(target)
        return {
            "month": target,
            "entries": entries,
            "summary": summarize_month(target, entries),
        }

    def add(
        self,
        entry_id: str | None,
        kind: str,
        title: str,
        start: str,
        end: str,
        break_minutes: int = 0,
        hourly_yen: int | None = None,
    ) -> dict:
        effective_id = entry_id if entry_id is not None and entry_id.strip() else f"cal-{uuid.uuid4().hex[:12]}"
        clean_id, kind, clean_title, clean_start, clean_end, break_minutes, hourly_yen = _validate_entry(
            effective_id, kind, title, start, end, break_minutes, hourly_yen
        )
        fields = (kind, clean_title, clean_start, clean_end, break_minutes, hourly_yen)
        with self._connect() as db:
            db.execute(
                "INSERT INTO entries VALUES (?, ?, ?, ?, ?, ?, ?) ON CONFLICT(id) DO NOTHING",
                (clean_id, *fields),
            )
            existing = db.execute("SELECT * FROM entries WHERE id = ?", (clean_id,)).fetchone()
            if tuple(existing)[1:] != fields:
                raise CalendarError("id_conflict", "同じIDに異なる予定が登録されています", 409)
            return _format_row(existing)

    def edit(
        self,
        entry_id: str,
        kind: str,
        title: str,
        start: str,
        end: str,
        break_minutes: int = 0,
        hourly_yen: int | None = None,
    ) -> dict:
        clean_id, kind, clean_title, clean_start, clean_end, break_minutes, hourly_yen = _validate_entry(
            entry_id, kind, title, start, end, break_minutes, hourly_yen
        )
        fields = (kind, clean_title, clean_start, clean_end, break_minutes, hourly_yen)
        with self._connect() as db:
            updated = db.execute(
                """UPDATE entries SET kind=?, title=?, start=?, end=?,
                    break_minutes=?, hourly_yen=? WHERE id=?""",
                (*fields, clean_id),
            )
            if not updated.rowcount:
                raise CalendarError("entry_not_found", "指定された予定がありません", 404)
            row = db.execute("SELECT * FROM entries WHERE id = ?", (clean_id,)).fetchone()
            return _format_row(row)

    def delete(self, entry_id: str) -> dict:
        clean_id = _validate_id(entry_id)
        with self._connect() as db:
            deleted = db.execute("DELETE FROM entries WHERE id = ?", (clean_id,))
            return {"id": clean_id, "deleted": bool(deleted.rowcount)}


def render_month(month: datetime, entries: list[dict]) -> str:
    weeks = []
    for week in pycalendar.Calendar(firstweekday=6).monthdatescalendar(month.year, month.month):
        cells = []
        for day in week:
            if day.month != month.month:
                cells.append("<td></td>")
                continue
            date = day.isoformat()
            items = []
            for entry in entries:
                if entry["start"][:10] <= date and entry["end"] > date + "T00:00":
                    start = entry["start"][11:] if entry["start"][:10] == date else "継続"
                    kind = "勤務" if entry["kind"] == "shift" else "予定"
                    items.append(f'<li>{kind} {start} {escape(entry["title"])}</li>')
            cells.append(f'<td><b>{day.day}</b><ul>{"".join(items)}</ul></td>')
        weeks.append("<tr>" + "".join(cells) + "</tr>")
    return f"""<!doctype html><html lang="ja"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Hermes カレンダー</title><style>
body{{font:1rem system-ui;margin:1rem;color:#202428}}table{{border-collapse:collapse;width:100%;table-layout:fixed}}
td,th{{padding:.3rem;border:1px solid #ccd2d6;vertical-align:top}}td{{height:5rem}}
ul{{padding:0;list-style:none}}li{{font-size:.85rem;overflow-wrap:anywhere;margin:.3rem 0}}
</style><h1>{month.year}年{month.month}月</h1><table aria-label="Hermes カレンダー"><thead><tr>
{"".join(f"<th>{day}</th>" for day in "日月火水木金土")}</tr></thead><tbody>{"".join(weeks)}</tbody></table></html>"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    for action in ("add", "edit"):
        cmd = commands.add_parser(action)
        cmd.add_argument("id", help="Stable ID. Reuse it when retrying an add.")
        cmd.add_argument("kind", choices=KINDS)
        cmd.add_argument("title")
        cmd.add_argument("start", type=timestamp)
        cmd.add_argument("end", type=timestamp)
        cmd.add_argument("--break-minutes", type=int, default=0)
        cmd.add_argument("--hourly-yen", type=int)
    commands.add_parser("delete").add_argument("id")
    monthly = commands.add_parser("month")
    monthly.add_argument("month", help="YYYY-MM")
    monthly.add_argument("--html", action="store_true", help="Render a standalone monthly calendar")
    args = parser.parse_args()

    store = CalendarStore()
    try:
        if args.command == "month":
            month = _validate_month(args.month)
            result = store.list_month(args.month)
        elif args.command == "delete":
            result = store.delete(args.id)
        elif args.command == "add":
            store.add(
                args.id,
                args.kind,
                args.title,
                args.start,
                args.end,
                args.break_minutes,
                args.hourly_yen,
            )
            result = {"id": args.id.strip()}
        else:
            store.edit(
                args.id,
                args.kind,
                args.title,
                args.start,
                args.end,
                args.break_minutes,
                args.hourly_yen,
            )
            result = {"id": args.id.strip()}
    except CalendarError as error:
        parser.error(error.message)

    if args.command == "month" and args.html:
        print(render_month(month, result))
    else:
        print(json.dumps(result, ensure_ascii=False))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, sqlite3.Error, OSError) as error:
        sys.exit(str(error))
