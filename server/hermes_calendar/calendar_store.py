"""Personal Hermes calendar, shift payroll, and todo store. All times are local Japanese wall times."""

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
from datetime import date, datetime, timedelta, timezone
from html import escape
from pathlib import Path

JST = timezone(timedelta(hours=9))
MONTH_PATTERN = re.compile(r"^\d{4}-(0[1-9]|1[0-2])$")
YEAR_PATTERN = re.compile(r"^\d{4}$")
DATE_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}$")
ID_MAX_LENGTH = 160
TITLE_MAX_LENGTH = 200
NOTE_MAX_LENGTH = 2000
URL_MAX_LENGTH = 1000
KINDS = ("shift", "event", "deadline")
VALID_SOURCES = ("hermes", "google", "career", "today_home", "device")

DEFAULT_SETTINGS = {
    "google_sync_enabled": True,
    "google_selected_calendars": [],
    "google_write_calendar_id": "primary",
    "google_auto_push_shifts": False,
    "google_auto_push_deadlines": False,
    "deadline_sync_career": True,
    "deadline_sync_today": True,
    "annual_income_cap_yen": 1030000,
}

ENTRY_EXTRA_COLUMNS = (
    ("workplace_id", "TEXT"),
    ("transport_yen", "INTEGER"),
    ("night_multiplier", "REAL"),
    ("overtime_multiplier", "REAL"),
    ("weekend_bonus_yen", "INTEGER"),
    ("source", "TEXT NOT NULL DEFAULT 'hermes'"),
    ("source_ref", "TEXT"),
    ("url", "TEXT"),
    ("note", "TEXT"),
    ("completed", "INTEGER NOT NULL DEFAULT 0"),
    ("google_calendar_id", "TEXT"),
    ("google_event_id", "TEXT"),
)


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


def current_jst_now() -> datetime:
    return datetime.now(JST)


def current_jst_month() -> str:
    return current_jst_now().strftime("%Y-%m")


def current_jst_date() -> str:
    return current_jst_now().strftime("%Y-%m-%d")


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
        raise CalendarError("invalid_id", f"IDは1〜{ID_MAX_LENGTH}文字で指定してください", 422)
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


def _validate_year(year_value: str) -> int:
    if not isinstance(year_value, str) or not YEAR_PATTERN.fullmatch(year_value):
        raise CalendarError("invalid_year", "年は YYYY 形式で指定してください", 422)
    return int(year_value)


def _clean_optional_text(value: str | None, max_len: int, code: str, label: str) -> str | None:
    if value is None:
        return None
    if not isinstance(value, str):
        raise CalendarError(code, f"{label}は文字列で指定してください", 422)
    cleaned = value.strip()
    if not cleaned:
        return None
    if len(cleaned) > max_len:
        raise CalendarError(code, f"{label}は{max_len}文字以内で指定してください", 422)
    return cleaned


def _validate_non_negative_int(value: int | None, code: str, label: str, allow_none: bool = True) -> int | None:
    if value is None:
        if allow_none:
            return None
        raise CalendarError(code, f"{label}を指定してください", 422)
    if isinstance(value, bool) or not isinstance(value, int) or value < 0:
        raise CalendarError(code, f"{label}は0以上の整数で指定してください", 422)
    return value


def _validate_multiplier(value: float | int | None, code: str, label: str) -> float | None:
    if value is None:
        return None
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise CalendarError(code, f"{label}は数値で指定してください", 422)
    num = float(value)
    if not (1.0 <= num <= 5.0):
        raise CalendarError(code, f"{label}は1.0〜5.0の範囲で指定してください", 422)
    return round(num, 3)


def count_night_minutes(start: str, end: str) -> int:
    """Count minutes overlapping the Japanese statutory late-night window (22:00-05:00)."""
    start_dt = datetime.fromisoformat(start)
    end_dt = datetime.fromisoformat(end)
    if end_dt <= start_dt:
        return 0
    total = 0
    cursor = start_dt
    # Walk day-by-day slices (at most a few iterations even for multi-day shifts)
    day_cursor = start_dt.replace(hour=0, minute=0, second=0, microsecond=0) - timedelta(days=1)
    limit = end_dt.replace(hour=0, minute=0, second=0, microsecond=0) + timedelta(days=2)
    while day_cursor < limit:
        for win_start, win_end in (
            (day_cursor, day_cursor + timedelta(hours=5)),
            (day_cursor + timedelta(hours=22), day_cursor + timedelta(hours=24)),
        ):
            lo = max(cursor, win_start)
            hi = min(end_dt, win_end)
            if hi > lo:
                total += int((hi - lo).total_seconds() // 60)
        day_cursor += timedelta(days=1)
    return total


def _effective_date(value):
    if isinstance(value, str):
        if MONTH_PATTERN.fullmatch(value):
            value += "-01"
        if DATE_PATTERN.fullmatch(value):
            try:
                return date.fromisoformat(value).isoformat()
            except ValueError:
                pass
    raise CalendarError("invalid_effective_from", "適用開始年月または日付を確認してください", 422)


def _validated_wage_rates(rates):
    if not isinstance(rates, list):
        raise CalendarError("invalid_wage_rates", "時給履歴はリストで指定してください", 422)
    result = {}
    for item in rates:
        if not isinstance(item, dict):
            raise CalendarError("invalid_wage_rates", "時給履歴を確認してください", 422)
        if not isinstance(item.get("note", ""), str):
            raise CalendarError("invalid_note", "メモは文字列で指定してください", 422)
        start = _effective_date(item.get("effective_from"))
        if start in result:
            raise CalendarError("duplicate_effective_from", "適用開始日が重複しています", 422)
        result[start] = dict(
            effective_from=start,
            hourly_yen=_validate_non_negative_int(item.get("hourly_yen"), "invalid_hourly_yen", "時給", False),
            night_multiplier=_validate_multiplier(item.get("night_multiplier"), "invalid_night_multiplier", "深夜倍率"),
            overtime_multiplier=_validate_multiplier(item.get("overtime_multiplier"), "invalid_overtime_multiplier", "残業倍率"),
            weekend_bonus_yen=_validate_non_negative_int(item.get("weekend_bonus_yen"), "invalid_weekend_bonus", "土日加算"),
            transport_yen=_validate_non_negative_int(item.get("transport_yen"), "invalid_transport", "交通費"),
            note=_clean_optional_text(item.get("note", ""), NOTE_MAX_LENGTH, "invalid_note", "メモ") or "",
        )
    return list(result.values())


def _validated_break_rules(rules):
    if not isinstance(rules, list):
        raise CalendarError("invalid_break_rules", "休憩規則はリストで指定してください", 422)
    result = {}
    for rule in rules:
        if not isinstance(rule, dict):
            raise CalendarError("invalid_break_rules", "休憩規則を確認してください", 422)
        minimum, minutes = rule.get("min_shift_minutes"), rule.get("break_minutes")
        if (type(minimum) is not int or type(minutes) is not int or not 0 <= minutes < minimum
                or minimum in result):
            raise CalendarError("invalid_break_rules", "休憩規則の時間と重複を確認してください", 422)
        result[minimum] = dict(min_shift_minutes=minimum, break_minutes=minutes)
    return [result[key] for key in sorted(result)]


def resolve_workplace_rate(workplace: dict, shift_date: str) -> dict:
    rates = ((_effective_date(rate["effective_from"]), rate) for rate in workplace.get("wage_rates", []))
    start, tier = max(((day, rate) for day, rate in rates if day <= shift_date[:10]),
                      key=lambda pair: pair[0], default=(None, {}))
    result = {"effective_from": start}
    for key, default in (("hourly_yen", 0), ("night_multiplier", 1.25), ("overtime_multiplier", 1.25),
                         ("weekend_bonus_yen", 0), ("transport_yen", 0)):
        result[key] = tier[key] if tier.get(key) is not None else workplace.get(key, default)
    return result


def resolve_default_break_minutes(workplace: dict, shift_minutes: int) -> int:
    if not workplace.get("break_rules"):
        return int(workplace.get("default_break_minutes") or 0)
    match = max((rule for rule in workplace["break_rules"] if rule["min_shift_minutes"] <= shift_minutes),
                key=lambda rule: rule["min_shift_minutes"], default={})
    return match.get("break_minutes", 0)


def compute_shift_pay(entry: dict, workplace: dict | None = None) -> dict:
    """Compute paid minutes, night/overtime/weekend allowances, and transport for a shift."""
    total_minutes = duration(entry["start"], entry["end"])
    break_minutes = int(entry.get("break_minutes") or 0)
    paid_minutes = max(0, total_minutes - break_minutes)

    raw_night = count_night_minutes(entry["start"], entry["end"])
    raw_day = max(0, total_minutes - raw_night)
    # Standard daytime-first break deduction
    rem_break = max(0, break_minutes - raw_day)
    paid_night = max(0, raw_night - rem_break)
    paid_regular = max(0, paid_minutes - paid_night)

    has_advanced_rules = (
        workplace is not None
        or entry.get("night_multiplier") is not None
        or entry.get("overtime_multiplier") is not None
        or entry.get("weekend_bonus_yen") is not None
        or entry.get("transport_yen") is not None
    )

    rate = resolve_workplace_rate(workplace, entry["start"]) if workplace is not None else {}
    hourly = entry.get("hourly_yen")
    if hourly is None and workplace is not None:
        hourly = rate["hourly_yen"]

    result: dict = {
        "paid_minutes": paid_minutes,
        "regular_minutes": paid_regular,
        "night_minutes": paid_night,
        "overtime_minutes": 0,
    }

    if not has_advanced_rules:
        if hourly is not None:
            est = paid_minutes * hourly // 60
            result["estimated_yen"] = est
            result["wage_only_yen"] = est
            result["base_yen"] = est
            result["night_bonus_yen"] = 0
            result["overtime_bonus_yen"] = 0
            result["weekend_bonus_total_yen"] = 0
            result["effective_transport_yen"] = 0
        return result

    night_mult = (
        float(entry["night_multiplier"])
        if entry.get("night_multiplier") is not None
        else float(rate["night_multiplier"])
        if workplace is not None
        else 1.0
    )
    ot_mult = (
        float(entry["overtime_multiplier"])
        if entry.get("overtime_multiplier") is not None
        else float(rate["overtime_multiplier"])
        if workplace is not None
        else 1.0
    )
    ot_threshold = int(workplace["overtime_threshold_minutes"]) if workplace is not None else 480
    weekend_bonus = (
        int(entry["weekend_bonus_yen"])
        if entry.get("weekend_bonus_yen") is not None
        else int(rate["weekend_bonus_yen"])
        if workplace is not None
        else 0
    )
    transport = (
        int(entry["transport_yen"])
        if entry.get("transport_yen") is not None
        else int(rate["transport_yen"])
        if workplace is not None
        else 0
    )

    overtime_minutes = max(0, paid_minutes - ot_threshold) if ot_mult > 1.0 else 0
    result["overtime_minutes"] = overtime_minutes
    result["effective_transport_yen"] = transport

    if hourly is not None:
        base_yen = paid_minutes * hourly // 60
        night_bonus_yen = round(paid_night * hourly * max(0.0, night_mult - 1.0) / 60)
        overtime_bonus_yen = round(overtime_minutes * hourly * max(0.0, ot_mult - 1.0) / 60)
        start_dt = datetime.fromisoformat(entry["start"])
        is_weekend = start_dt.weekday() >= 5
        weekend_bonus_total_yen = (paid_minutes * weekend_bonus // 60) if is_weekend and weekend_bonus > 0 else 0
        wage_only = base_yen + night_bonus_yen + overtime_bonus_yen + weekend_bonus_total_yen
        result["base_yen"] = base_yen
        result["night_bonus_yen"] = night_bonus_yen
        result["overtime_bonus_yen"] = overtime_bonus_yen
        result["weekend_bonus_total_yen"] = weekend_bonus_total_yen
        result["wage_only_yen"] = wage_only
        result["estimated_yen"] = wage_only + transport
    return result


def _validate_entry(
    entry_id: str,
    kind: str,
    title: str,
    start: str,
    end: str,
    break_minutes: int = 0,
    hourly_yen: int | None = None,
    workplace_id: str | None = None,
    transport_yen: int | None = None,
    night_multiplier: float | None = None,
    overtime_multiplier: float | None = None,
    weekend_bonus_yen: int | None = None,
    source: str = "hermes",
    source_ref: str | None = None,
    url: str | None = None,
    note: str | None = None,
    completed: bool = False,
) -> dict:
    clean_id = _validate_id(entry_id)
    if kind not in KINDS:
        raise CalendarError("invalid_kind", "種別は shift / event / deadline のいずれかを指定してください", 422)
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

    clean_wp = _clean_optional_text(workplace_id, ID_MAX_LENGTH, "invalid_workplace_id", "勤務先ID")
    clean_transport = _validate_non_negative_int(transport_yen, "invalid_transport", "交通費")
    clean_night = _validate_multiplier(night_multiplier, "invalid_night_multiplier", "深夜倍率")
    clean_ot = _validate_multiplier(overtime_multiplier, "invalid_overtime_multiplier", "残業倍率")
    clean_weekend = _validate_non_negative_int(weekend_bonus_yen, "invalid_weekend_bonus", "土日加算")

    if kind != "shift" and (
        break_minutes
        or hourly_yen is not None
        or clean_wp is not None
        or clean_transport is not None
        or clean_night is not None
        or clean_ot is not None
        or clean_weekend is not None
    ):
        raise CalendarError("shift_only_fields", "休憩・時給・勤務先設定はシフト専用です", 422)

    if source not in VALID_SOURCES:
        raise CalendarError("invalid_source", "不明なソース種別です", 422)

    return {
        "id": clean_id,
        "kind": kind,
        "title": clean_title,
        "start": clean_start,
        "end": clean_end,
        "break_minutes": break_minutes,
        "hourly_yen": hourly_yen,
        "workplace_id": clean_wp,
        "transport_yen": clean_transport,
        "night_multiplier": clean_night,
        "overtime_multiplier": clean_ot,
        "weekend_bonus_yen": clean_weekend,
        "source": source,
        "source_ref": _clean_optional_text(source_ref, 300, "invalid_source_ref", "参照ID"),
        "url": _clean_optional_text(url, URL_MAX_LENGTH, "invalid_url", "URL"),
        "note": _clean_optional_text(note, NOTE_MAX_LENGTH, "invalid_note", "メモ"),
        "completed": 1 if completed else 0,
    }


def _format_workplace_row(row: sqlite3.Row, rates: list[dict]) -> dict:
    item = dict(row)
    item["archived"] = bool(item.get("archived"))
    item["wage_rates"] = rates
    item["break_rules"] = json.loads(item.pop("break_rules_json"))
    item["current_hourly_yen"] = resolve_workplace_rate(item, current_jst_date())["hourly_yen"]
    return item


def _format_row(row: sqlite3.Row, workplaces: dict[str, dict] | None = None) -> dict:
    raw = dict(row)
    entry: dict = {
        "id": raw["id"],
        "kind": raw["kind"],
        "title": raw["title"],
        "start": raw["start"],
        "end": raw["end"],
        "break_minutes": raw["break_minutes"],
        "hourly_yen": raw["hourly_yen"],
    }
    # Optional extended fields (omitted when default/empty only for strict legacy cleanliness? Keep explicit cleanly!)
    wp = workplaces.get(raw.get("workplace_id")) if workplaces and raw.get("workplace_id") else None
    if raw.get("workplace_id"):
        entry["workplace_id"] = raw["workplace_id"]
        if wp:
            entry["workplace_name"] = wp["name"]
    if raw.get("transport_yen") is not None:
        entry["transport_yen"] = raw["transport_yen"]
    if raw.get("night_multiplier") is not None:
        entry["night_multiplier"] = raw["night_multiplier"]
    if raw.get("overtime_multiplier") is not None:
        entry["overtime_multiplier"] = raw["overtime_multiplier"]
    if raw.get("weekend_bonus_yen") is not None:
        entry["weekend_bonus_yen"] = raw["weekend_bonus_yen"]
    source = raw.get("source") or "hermes"
    if source != "hermes":
        entry["source"] = source
    if raw.get("source_ref"):
        entry["source_ref"] = raw["source_ref"]
    if raw.get("url"):
        entry["url"] = raw["url"]
    if raw.get("note"):
        entry["note"] = raw["note"]
    if raw.get("completed"):
        entry["completed"] = True
    if raw.get("google_calendar_id"):
        entry["google_calendar_id"] = raw["google_calendar_id"]
    if raw.get("google_event_id"):
        entry["google_event_id"] = raw["google_event_id"]

    if entry["kind"] == "shift":
        pay = compute_shift_pay(raw, wp)
        entry["paid_minutes"] = pay["paid_minutes"]
        if pay.get("night_minutes"):
            entry["night_minutes"] = pay["night_minutes"]
        if pay.get("overtime_minutes"):
            entry["overtime_minutes"] = pay["overtime_minutes"]
        if "estimated_yen" in pay:
            entry["estimated_yen"] = pay["estimated_yen"]
            entry["wage_only_yen"] = pay["wage_only_yen"]
            if pay.get("night_bonus_yen"):
                entry["night_bonus_yen"] = pay["night_bonus_yen"]
            if pay.get("overtime_bonus_yen"):
                entry["overtime_bonus_yen"] = pay["overtime_bonus_yen"]
            if pay.get("weekend_bonus_total_yen"):
                entry["weekend_bonus_total_yen"] = pay["weekend_bonus_total_yen"]
            if pay.get("effective_transport_yen"):
                entry["effective_transport_yen"] = pay["effective_transport_yen"]
        entry["hourly_yen_is_override"] = raw["hourly_yen"] is not None
        if entry["hourly_yen"] is None and wp is not None:
            entry["hourly_yen"] = resolve_workplace_rate(wp, raw["start"])["hourly_yen"]
    return entry


def summarize_month(month_value: str, entries: list[dict]) -> dict:
    """Summarize shifts accounted by their start date (YYYY-MM) and list counts."""
    shift_count = 0
    paid_minutes = 0
    night_minutes = 0
    overtime_minutes = 0
    estimated_yen = 0
    wage_only_yen = 0
    transport_yen = 0
    unpriced_shift_count = 0
    carry_in_shift_count = 0
    event_count = 0
    deadline_count = 0

    for entry in entries:
        kind = entry["kind"]
        if kind == "shift":
            if entry["start"][:7] == month_value:
                shift_count += 1
                paid_minutes += int(entry.get("paid_minutes") or 0)
                night_minutes += int(entry.get("night_minutes") or 0)
                overtime_minutes += int(entry.get("overtime_minutes") or 0)
                if entry.get("estimated_yen") is not None:
                    est = int(entry["estimated_yen"])
                    wage = int(entry.get("wage_only_yen", est))
                    estimated_yen += est
                    wage_only_yen += wage
                    transport_yen += max(0, est - wage)
                else:
                    unpriced_shift_count += 1
            else:
                carry_in_shift_count += 1
        elif kind == "deadline":
            deadline_count += 1
        else:
            event_count += 1

    return {
        "accounting_rule": "start_date",
        "shift_count": shift_count,
        "paid_minutes": paid_minutes,
        "night_minutes": night_minutes,
        "overtime_minutes": overtime_minutes,
        "estimated_yen": estimated_yen,
        "wage_only_yen": wage_only_yen,
        "transport_yen": transport_yen,
        "unpriced_shift_count": unpriced_shift_count,
        "carry_in_shift_count": carry_in_shift_count,
        "event_count": event_count,
        "deadline_count": deadline_count,
    }


def cutoff_period_bounds(month_value: str, cutoff_day: int) -> tuple[str, str]:
    """Return inclusive (start_date, end_date) strings YYYY-MM-DD for a workplace cutoff_day.

    cutoff_day == 0 means full calendar month (1st .. last day).
    cutoff_day in 1..28 means (prev_month, cutoff_day+1) .. (month, cutoff_day).
    """
    month = _validate_month(month_value)
    year, mon = month.year, month.month
    last = pycalendar.monthrange(year, mon)[1]
    if cutoff_day <= 0 or cutoff_day >= last:
        return (f"{year:04d}-{mon:02d}-01", f"{year:04d}-{mon:02d}-{last:02d}")
    end_d = date(year, mon, cutoff_day)
    prev_year, prev_mon = (year - 1, 12) if mon == 1 else (year, mon - 1)
    prev_last = pycalendar.monthrange(prev_year, prev_mon)[1]
    prev_cutoff = min(cutoff_day, prev_last)
    start_d = date(prev_year, prev_mon, prev_cutoff) + timedelta(days=1)
    return (start_d.isoformat(), end_d.isoformat())


class CalendarStore:
    def __init__(self, db_path: str | Path | None = None, home: str | Path | None = None):
        self.path = Path(db_path).expanduser() if db_path is not None else resolve_db_path(home)

    def _migrate(self, db: sqlite3.Connection) -> None:
        db.execute(
            """CREATE TABLE IF NOT EXISTS entries (
                id TEXT PRIMARY KEY, kind TEXT NOT NULL, title TEXT NOT NULL,
                start TEXT NOT NULL, end TEXT NOT NULL, break_minutes INTEGER NOT NULL,
                hourly_yen INTEGER)"""
        )
        existing_cols = {row[1] for row in db.execute("PRAGMA table_info(entries)").fetchall()}
        for col_name, col_def in ENTRY_EXTRA_COLUMNS:
            if col_name not in existing_cols:
                db.execute(f"ALTER TABLE entries ADD COLUMN {col_name} {col_def}")

        db.execute(
            """CREATE TABLE IF NOT EXISTS workplaces (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                hourly_yen INTEGER NOT NULL DEFAULT 0,
                night_multiplier REAL NOT NULL DEFAULT 1.25,
                overtime_multiplier REAL NOT NULL DEFAULT 1.25,
                overtime_threshold_minutes INTEGER NOT NULL DEFAULT 480,
                weekend_bonus_yen INTEGER NOT NULL DEFAULT 0,
                transport_yen INTEGER NOT NULL DEFAULT 0,
                default_break_minutes INTEGER NOT NULL DEFAULT 0,
                cutoff_day INTEGER NOT NULL DEFAULT 0,
                color_key TEXT NOT NULL DEFAULT 'primary',
                archived INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )"""
        )
        if "break_rules_json" not in {row[1] for row in db.execute("PRAGMA table_info(workplaces)")}:
            db.execute("ALTER TABLE workplaces ADD COLUMN break_rules_json TEXT NOT NULL DEFAULT '[]'")
        db.execute("""CREATE TABLE IF NOT EXISTS workplace_wage_rates (
            id TEXT PRIMARY KEY, workplace_id TEXT NOT NULL, effective_from TEXT NOT NULL,
            hourly_yen INTEGER NOT NULL, night_multiplier REAL, overtime_multiplier REAL,
            weekend_bonus_yen INTEGER, transport_yen INTEGER, note TEXT NOT NULL DEFAULT '',
            UNIQUE(workplace_id, effective_from)
        )""")
        db.execute(
            """CREATE TABLE IF NOT EXISTS calendar_settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            )"""
        )
        db.execute(
            """CREATE TABLE IF NOT EXISTS manual_todos (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                due_date TEXT,
                priority INTEGER NOT NULL DEFAULT 2,
                note TEXT NOT NULL DEFAULT '',
                add_to_calendar INTEGER NOT NULL DEFAULT 0,
                done INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )"""
        )

    @contextmanager
    def _connect(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        db = sqlite3.connect(self.path, timeout=10)
        db.row_factory = sqlite3.Row
        try:
            with db:
                db.execute("BEGIN IMMEDIATE")
                self._migrate(db)
                yield db
        finally:
            db.close()

    def _workplaces_map(self, db: sqlite3.Connection) -> dict[str, dict]:
        by_workplace = {}
        for row in db.execute("SELECT * FROM workplace_wage_rates ORDER BY workplace_id, effective_from"):
            rate = dict(row)
            by_workplace.setdefault(rate.pop("workplace_id"), []).append(rate)
        return {row["id"]: _format_workplace_row(row, by_workplace.get(row["id"], []))
                for row in db.execute("SELECT * FROM workplaces ORDER BY archived, name, id")}

    # --- Settings ---
    def get_settings(self) -> dict:
        settings = dict(DEFAULT_SETTINGS)
        with self._connect() as db:
            for row in db.execute("SELECT key, value FROM calendar_settings").fetchall():
                try:
                    settings[row["key"]] = json.loads(row["value"])
                except json.JSONDecodeError:
                    pass
        return settings

    def update_settings(self, patch: dict) -> dict:
        current = self.get_settings()
        for key, default in DEFAULT_SETTINGS.items():
            if key not in patch or patch[key] is None:
                continue
            val = patch[key]
            if isinstance(default, bool):
                if not isinstance(val, bool):
                    raise CalendarError("invalid_settings", f"{key} は真偽値で指定してください", 422)
                current[key] = val
            elif isinstance(default, int):
                if isinstance(val, bool) or not isinstance(val, int) or val < 0:
                    raise CalendarError("invalid_settings", f"{key} は0以上の整数で指定してください", 422)
                current[key] = val
            elif isinstance(default, str):
                if not isinstance(val, str) or not val.strip():
                    raise CalendarError("invalid_settings", f"{key} は文字列で指定してください", 422)
                current[key] = val.strip()
            elif isinstance(default, list):
                if not isinstance(val, list) or not all(isinstance(x, str) for x in val):
                    raise CalendarError("invalid_settings", f"{key} は文字列リストで指定してください", 422)
                current[key] = [x.strip() for x in val if x.strip()]
        with self._connect() as db:
            for key, val in current.items():
                db.execute(
                    "INSERT INTO calendar_settings(key, value) VALUES(?, ?) "
                    "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                    (key, json.dumps(val, ensure_ascii=False)),
                )
        return current

    # --- Workplaces ---
    def list_workplaces(self, include_archived: bool = False) -> list[dict]:
        with self._connect() as db:
            return [wp for wp in self._workplaces_map(db).values() if include_archived or not wp["archived"]]

    def save_workplace(
        self,
        workplace_id: str | None,
        name: str,
        hourly_yen: int,
        night_multiplier: float = 1.25,
        overtime_multiplier: float = 1.25,
        overtime_threshold_minutes: int = 480,
        weekend_bonus_yen: int = 0,
        transport_yen: int = 0,
        default_break_minutes: int = 0,
        cutoff_day: int = 0,
        color_key: str = "primary",
        archived: bool = False,
        wage_rates: list[dict] | None = None,
        break_rules: list[dict] | None = None,
    ) -> dict:
        clean_id = _validate_id(workplace_id) if workplace_id and workplace_id.strip() else f"wp-{uuid.uuid4().hex[:10]}"
        if not isinstance(name, str) or not name.strip() or len(name.strip()) > 80:
            raise CalendarError("invalid_name", "勤務先名は1〜80文字で指定してください", 422)
        clean_name = name.strip()
        clean_hourly = _validate_non_negative_int(hourly_yen, "invalid_hourly_yen", "基本時給", allow_none=False)
        clean_night = _validate_multiplier(night_multiplier, "invalid_night_multiplier", "深夜倍率") or 1.25
        clean_ot = _validate_multiplier(overtime_multiplier, "invalid_overtime_multiplier", "残業倍率") or 1.25
        clean_ot_thresh = _validate_non_negative_int(
            overtime_threshold_minutes, "invalid_overtime_threshold", "残業基準時間", allow_none=False
        )
        if not 1 <= clean_ot_thresh <= 1440:
            raise CalendarError("invalid_overtime_threshold", "残業基準は1〜1440分で指定してください", 422)
        rates = _validated_wage_rates(wage_rates) if wage_rates is not None else None
        rules = _validated_break_rules(break_rules) if break_rules is not None else None
        clean_weekend = _validate_non_negative_int(weekend_bonus_yen, "invalid_weekend_bonus", "土日加算", allow_none=False)
        clean_transport = _validate_non_negative_int(transport_yen, "invalid_transport", "交通費", allow_none=False)
        clean_break = _validate_non_negative_int(default_break_minutes, "invalid_break", "標準休憩", allow_none=False)
        if isinstance(cutoff_day, bool) or not isinstance(cutoff_day, int) or not (0 <= cutoff_day <= 28):
            raise CalendarError("invalid_cutoff_day", "締め日は0（末日）または1〜28で指定してください", 422)
        clean_color = color_key if color_key in ("primary", "secondary", "tertiary") else "primary"
        now_iso = current_jst_now().isoformat(timespec="seconds")
        with self._connect() as db:
            existing = db.execute("SELECT created_at FROM workplaces WHERE id = ?", (clean_id,)).fetchone()
            created_at = existing["created_at"] if existing else now_iso
            db.execute(
                """INSERT INTO workplaces (
                    id, name, hourly_yen, night_multiplier, overtime_multiplier,
                    overtime_threshold_minutes, weekend_bonus_yen, transport_yen,
                    default_break_minutes, cutoff_day, color_key, archived, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    name=excluded.name, hourly_yen=excluded.hourly_yen,
                    night_multiplier=excluded.night_multiplier,
                    overtime_multiplier=excluded.overtime_multiplier,
                    overtime_threshold_minutes=excluded.overtime_threshold_minutes,
                    weekend_bonus_yen=excluded.weekend_bonus_yen,
                    transport_yen=excluded.transport_yen,
                    default_break_minutes=excluded.default_break_minutes,
                    cutoff_day=excluded.cutoff_day, color_key=excluded.color_key,
                    archived=excluded.archived, updated_at=excluded.updated_at""",
                (
                    clean_id,
                    clean_name,
                    clean_hourly,
                    clean_night,
                    clean_ot,
                    clean_ot_thresh,
                    clean_weekend,
                    clean_transport,
                    clean_break,
                    cutoff_day,
                    clean_color,
                    1 if archived else 0,
                    created_at,
                    now_iso,
                ),
            )
            if rules is not None:
                db.execute("UPDATE workplaces SET break_rules_json=? WHERE id=?", (json.dumps(rules), clean_id))
            if rates is not None:
                db.execute("DELETE FROM workplace_wage_rates WHERE workplace_id=?", (clean_id,))
                db.executemany("""INSERT INTO workplace_wage_rates
                    (id, workplace_id, effective_from, hourly_yen, night_multiplier, overtime_multiplier,
                     weekend_bonus_yen, transport_yen, note) VALUES
                    (:id,:workplace_id,:effective_from,:hourly_yen,:night_multiplier,:overtime_multiplier,
                     :weekend_bonus_yen,:transport_yen,:note)""",
                    [dict(rate, id=uuid.uuid4().hex, workplace_id=clean_id) for rate in rates])
            return self._workplaces_map(db)[clean_id]

    def delete_workplace(self, workplace_id: str) -> dict:
        clean_id = _validate_id(workplace_id)
        with self._connect() as db:
            used = db.execute("SELECT COUNT(*) FROM entries WHERE workplace_id = ?", (clean_id,)).fetchone()[0]
            if used > 0:
                db.execute("UPDATE workplaces SET archived = 1 WHERE id = ?", (clean_id,))
                return {"id": clean_id, "deleted": False, "archived": True}
            db.execute("DELETE FROM workplace_wage_rates WHERE workplace_id=?", (clean_id,))
            deleted = db.execute("DELETE FROM workplaces WHERE id = ?", (clean_id,))
            return {"id": clean_id, "deleted": bool(deleted.rowcount), "archived": False}

    # --- Entries ---
    def get_entry(self, entry_id: str) -> dict | None:
        clean_id = _validate_id(entry_id)
        with self._connect() as db:
            workplaces = self._workplaces_map(db)
            row = db.execute("SELECT * FROM entries WHERE id = ?", (clean_id,)).fetchone()
            return _format_row(row, workplaces) if row else None

    def list_range(self, lower: str, upper: str) -> list[dict]:
        with self._connect() as db:
            workplaces = self._workplaces_map(db)
            rows = db.execute(
                "SELECT * FROM entries WHERE start <= ? AND end > ? ORDER BY start, id",
                (upper, lower),
            ).fetchall()
            return [_format_row(row, workplaces) for row in rows]

    def list_month(self, month_value: str) -> list[dict]:
        month = _validate_month(month_value)
        lower = month.strftime("%Y-%m-01T00:00")
        last = pycalendar.monthrange(month.year, month.month)[1]
        upper = month.strftime(f"%Y-%m-{last:02d}T23:59")
        return self.list_range(lower, upper)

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
        workplace_id: str | None = None,
        transport_yen: int | None = None,
        night_multiplier: float | None = None,
        overtime_multiplier: float | None = None,
        weekend_bonus_yen: int | None = None,
        source: str = "hermes",
        source_ref: str | None = None,
        url: str | None = None,
        note: str | None = None,
        completed: bool = False,
    ) -> dict:
        effective_id = entry_id if entry_id is not None and entry_id.strip() else f"cal-{uuid.uuid4().hex[:12]}"
        data = _validate_entry(
            effective_id,
            kind,
            title,
            start,
            end,
            break_minutes,
            hourly_yen,
            workplace_id=workplace_id,
            transport_yen=transport_yen,
            night_multiplier=night_multiplier,
            overtime_multiplier=overtime_multiplier,
            weekend_bonus_yen=weekend_bonus_yen,
            source=source,
            source_ref=source_ref,
            url=url,
            note=note,
            completed=completed,
        )
        with self._connect() as db:
            workplaces = self._workplaces_map(db)
            if data["workplace_id"] and data["workplace_id"] not in workplaces:
                raise CalendarError("workplace_not_found", "指定された勤務先が見つかりません", 404)

            cols = (
                "id",
                "kind",
                "title",
                "start",
                "end",
                "break_minutes",
                "hourly_yen",
                "workplace_id",
                "transport_yen",
                "night_multiplier",
                "overtime_multiplier",
                "weekend_bonus_yen",
                "source",
                "source_ref",
                "url",
                "note",
                "completed",
            )
            values = tuple(data[c] for c in cols)
            db.execute(
                f"INSERT INTO entries ({', '.join(cols)}) VALUES ({', '.join('?' for _ in cols)}) ON CONFLICT(id) DO NOTHING",
                values,
            )
            existing = db.execute("SELECT * FROM entries WHERE id = ?", (data["id"],)).fetchone()
            comparable = tuple(existing[c] for c in cols)
            if comparable != values:
                raise CalendarError("id_conflict", "同じIDに異なる予定が登録されています", 409)
            return _format_row(existing, workplaces)

    def edit(
        self,
        entry_id: str,
        kind: str,
        title: str,
        start: str,
        end: str,
        break_minutes: int = 0,
        hourly_yen: int | None = None,
        workplace_id: str | None = None,
        transport_yen: int | None = None,
        night_multiplier: float | None = None,
        overtime_multiplier: float | None = None,
        weekend_bonus_yen: int | None = None,
        url: str | None = None,
        note: str | None = None,
        completed: bool | None = None,
    ) -> dict:
        data = _validate_entry(
            entry_id,
            kind,
            title,
            start,
            end,
            break_minutes,
            hourly_yen,
            workplace_id=workplace_id,
            transport_yen=transport_yen,
            night_multiplier=night_multiplier,
            overtime_multiplier=overtime_multiplier,
            weekend_bonus_yen=weekend_bonus_yen,
            url=url,
            note=note,
            completed=bool(completed) if completed is not None else False,
        )
        with self._connect() as db:
            workplaces = self._workplaces_map(db)
            if data["workplace_id"] and data["workplace_id"] not in workplaces:
                raise CalendarError("workplace_not_found", "指定された勤務先が見つかりません", 404)
            existing = db.execute("SELECT * FROM entries WHERE id = ?", (data["id"],)).fetchone()
            if not existing:
                raise CalendarError("entry_not_found", "指定された予定がありません", 404)
            eff_completed = data["completed"] if completed is not None else existing["completed"]
            db.execute(
                """UPDATE entries SET kind=?, title=?, start=?, end=?,
                    break_minutes=?, hourly_yen=?, workplace_id=?, transport_yen=?,
                    night_multiplier=?, overtime_multiplier=?, weekend_bonus_yen=?,
                    url=?, note=?, completed=? WHERE id=?""",
                (
                    data["kind"],
                    data["title"],
                    data["start"],
                    data["end"],
                    data["break_minutes"],
                    data["hourly_yen"],
                    data["workplace_id"],
                    data["transport_yen"],
                    data["night_multiplier"],
                    data["overtime_multiplier"],
                    data["weekend_bonus_yen"],
                    data["url"],
                    data["note"],
                    eff_completed,
                    data["id"],
                ),
            )
            row = db.execute("SELECT * FROM entries WHERE id = ?", (data["id"],)).fetchone()
            return _format_row(row, workplaces)

    def set_google_link(self, entry_id: str, google_calendar_id: str | None, google_event_id: str | None) -> dict | None:
        clean_id = _validate_id(entry_id)
        with self._connect() as db:
            db.execute(
                "UPDATE entries SET google_calendar_id = ?, google_event_id = ? WHERE id = ?",
                (google_calendar_id, google_event_id, clean_id),
            )
            workplaces = self._workplaces_map(db)
            row = db.execute("SELECT * FROM entries WHERE id = ?", (clean_id,)).fetchone()
            return _format_row(row, workplaces) if row else None

    def delete(self, entry_id: str) -> dict:
        clean_id = _validate_id(entry_id)
        with self._connect() as db:
            existing = db.execute(
                "SELECT google_calendar_id, google_event_id FROM entries WHERE id = ?", (clean_id,)
            ).fetchone()
            deleted = db.execute("DELETE FROM entries WHERE id = ?", (clean_id,))
            result = {"id": clean_id, "deleted": bool(deleted.rowcount)}
            if existing and existing["google_event_id"]:
                result["google_calendar_id"] = existing["google_calendar_id"]
                result["google_event_id"] = existing["google_event_id"]
            return result

    def reconcile_source_entries(self, source: str, items: list[dict]) -> dict:
        """Idempotently upsert synced entries for a given source (career / today_home) and prune stale ones."""
        if source not in ("career", "today_home"):
            raise CalendarError("invalid_source", "同期対象外のソースです", 422)
        seen_ids: set[str] = set()
        upserted = 0
        removed = 0
        with self._connect() as db:
            for item in items:
                data = _validate_entry(
                    item["id"],
                    item.get("kind", "deadline"),
                    item["title"],
                    item["start"],
                    item["end"],
                    break_minutes=0,
                    hourly_yen=None,
                    source=source,
                    source_ref=item.get("source_ref"),
                    url=item.get("url"),
                    note=item.get("note"),
                    completed=bool(item.get("completed", False)),
                )
                seen_ids.add(data["id"])
                db.execute(
                    """INSERT INTO entries (
                        id, kind, title, start, end, break_minutes, hourly_yen,
                        source, source_ref, url, note, completed
                    ) VALUES (?, ?, ?, ?, ?, 0, NULL, ?, ?, ?, ?, ?)
                    ON CONFLICT(id) DO UPDATE SET
                        kind=excluded.kind, title=excluded.title,
                        start=excluded.start, end=excluded.end,
                        source=excluded.source, source_ref=excluded.source_ref,
                        url=excluded.url, note=excluded.note, completed=excluded.completed""",
                    (
                        data["id"],
                        data["kind"],
                        data["title"],
                        data["start"],
                        data["end"],
                        source,
                        data["source_ref"],
                        data["url"],
                        data["note"],
                        data["completed"],
                    ),
                )
                upserted += 1

            existing_ids = {
                row["id"] for row in db.execute("SELECT id FROM entries WHERE source = ?", (source,)).fetchall()
            }
            for stale_id in existing_ids - seen_ids:
                db.execute("DELETE FROM entries WHERE id = ? AND source = ?", (stale_id, source))
                removed += 1
        return {"source": source, "upserted": upserted, "removed": removed}

    # --- Payroll Summary & Annual Wall ---
    def payroll_payload(
        self,
        month_value: str | None = None,
        year_value: str | None = None,
        mode: str = "calendar",
    ) -> dict:
        target_month = month_value or current_jst_month()
        _validate_month(target_month)
        target_year = _validate_year(year_value) if year_value else int(target_month[:4])
        effective_mode = "cutoff" if mode == "cutoff" else "calendar"
        settings = self.get_settings()
        cap_yen = int(settings.get("annual_income_cap_yen") or 1030000)

        with self._connect() as db:
            workplaces = self._workplaces_map(db)
            all_shifts = [
                _format_row(r, workplaces)
                for r in db.execute("SELECT * FROM entries WHERE kind = 'shift' ORDER BY start, id").fetchall()
            ]

        # Group shifts for the requested month (calendar month vs per-workplace cutoff period)
        by_wp: dict[str, dict] = {}
        month_shifts: list[dict] = []

        for shift in all_shifts:
            wp_id = shift.get("workplace_id") or ""
            wp = workplaces.get(wp_id)
            start_day = shift["start"][:10]
            if effective_mode == "cutoff" and wp and wp["cutoff_day"] > 0:
                lo_day, hi_day = cutoff_period_bounds(target_month, wp["cutoff_day"])
                in_period = lo_day <= start_day <= hi_day
            else:
                in_period = shift["start"][:7] == target_month
            if not in_period:
                continue
            month_shifts.append(shift)
            bucket_key = wp_id or "__unassigned__"
            if bucket_key not in by_wp:
                lo_d, hi_d = cutoff_period_bounds(
                    target_month, wp["cutoff_day"] if (effective_mode == "cutoff" and wp) else 0
                )
                by_wp[bucket_key] = {
                    "workplace_id": wp_id or None,
                    "workplace_name": wp["name"] if wp else "勤務先未設定",
                    "cutoff_day": wp["cutoff_day"] if wp else 0,
                    "period_start": lo_d,
                    "period_end": hi_d,
                    "shift_count": 0,
                    "paid_minutes": 0,
                    "night_minutes": 0,
                    "overtime_minutes": 0,
                    "wage_yen": 0,
                    "night_bonus_yen": 0,
                    "overtime_bonus_yen": 0,
                    "weekend_bonus_yen": 0,
                    "transport_yen": 0,
                    "total_yen": 0,
                }
            b = by_wp[bucket_key]
            b["shift_count"] += 1
            b["paid_minutes"] += int(shift.get("paid_minutes") or 0)
            b["night_minutes"] += int(shift.get("night_minutes") or 0)
            b["overtime_minutes"] += int(shift.get("overtime_minutes") or 0)
            est = int(shift.get("estimated_yen") or 0)
            wage = int(shift.get("wage_only_yen", est))
            b["wage_yen"] += wage
            b["night_bonus_yen"] += int(shift.get("night_bonus_yen") or 0)
            b["overtime_bonus_yen"] += int(shift.get("overtime_bonus_yen") or 0)
            b["weekend_bonus_yen"] += int(shift.get("weekend_bonus_total_yen") or 0)
            b["transport_yen"] += max(0, est - wage)
            b["total_yen"] += est

        # Annual rollup (start-date accounting by calendar year YYYY)
        today_str = current_jst_date()
        monthly_buckets = {
            f"{target_year:04d}-{m:02d}": {
                "month": f"{target_year:04d}-{m:02d}",
                "shift_count": 0,
                "paid_minutes": 0,
                "wage_yen": 0,
                "transport_yen": 0,
                "total_yen": 0,
            }
            for m in range(1, 13)
        }
        ytd_wage = 0
        ytd_total = 0
        planned_wage = 0
        planned_total = 0
        for shift in all_shifts:
            m_key = shift["start"][:7]
            if not m_key.startswith(f"{target_year:04d}-"):
                continue
            est = int(shift.get("estimated_yen") or 0)
            wage = int(shift.get("wage_only_yen", est))
            trans = max(0, est - wage)
            mb = monthly_buckets[m_key]
            mb["shift_count"] += 1
            mb["paid_minutes"] += int(shift.get("paid_minutes") or 0)
            mb["wage_yen"] += wage
            mb["transport_yen"] += trans
            mb["total_yen"] += est
            planned_wage += wage
            planned_total += est
            if shift["start"][:10] <= today_str:
                ytd_wage += wage
                ytd_total += est

        total_paid = sum(b["paid_minutes"] for b in by_wp.values())
        total_night = sum(b["night_minutes"] for b in by_wp.values())
        total_ot = sum(b["overtime_minutes"] for b in by_wp.values())
        total_wage = sum(b["wage_yen"] for b in by_wp.values())
        total_transport = sum(b["transport_yen"] for b in by_wp.values())
        total_yen = sum(b["total_yen"] for b in by_wp.values())

        return {
            "month": target_month,
            "year": target_year,
            "mode": effective_mode,
            "accounting_rule": "start_date",
            "month_totals": {
                "shift_count": len(month_shifts),
                "paid_minutes": total_paid,
                "night_minutes": total_night,
                "overtime_minutes": total_ot,
                "wage_yen": total_wage,
                "transport_yen": total_transport,
                "total_yen": total_yen,
            },
            "workplace_breakdown": sorted(by_wp.values(), key=lambda x: (-x["total_yen"], x["workplace_name"])),
            "workplaces": list(workplaces.values()),
            "annual": {
                "year": target_year,
                "cap_yen": cap_yen,
                "ytd_wage_yen": ytd_wage,
                "ytd_total_yen": ytd_total,
                "planned_wage_yen": planned_wage,
                "planned_total_yen": planned_total,
                "remaining_ytd_yen": cap_yen - ytd_wage,
                "remaining_planned_yen": cap_yen - planned_wage,
                "months": list(monthly_buckets.values()),
            },
        }

    # --- Manual Todos (for refreshed Today Hub) ---
    def list_todos(self) -> list[dict]:
        with self._connect() as db:
            rows = db.execute(
                "SELECT * FROM manual_todos ORDER BY done ASC, priority ASC, COALESCE(due_date, '9999-12-31') ASC, created_at ASC"
            ).fetchall()
            out = []
            for r in rows:
                item = dict(r)
                item["done"] = bool(item["done"])
                item["add_to_calendar"] = bool(item["add_to_calendar"])
                out.append(item)
            return out

    def add_todo(
        self,
        title: str,
        due_date: str | None = None,
        priority: int = 2,
        note: str = "",
        add_to_calendar: bool = False,
        todo_id: str | None = None,
    ) -> dict:
        if not isinstance(title, str) or not title.strip() or len(title.strip()) > TITLE_MAX_LENGTH:
            raise CalendarError("invalid_title", "やることを1〜200文字で入力してください", 422)
        clean_title = title.strip()
        clean_due = _clean_optional_text(due_date, 32, "invalid_due_date", "期限")
        if clean_due is not None:
            if not DATE_PATTERN.fullmatch(clean_due):
                try:
                    clean_due = timestamp(clean_due)
                except ValueError:
                    raise CalendarError(
                        "invalid_due_date", "期限は YYYY-MM-DD または YYYY-MM-DDTHH:MM 形式で指定してください", 422
                    ) from None
        if isinstance(priority, bool) or priority not in (1, 2, 3):
            raise CalendarError("invalid_priority", "優先度は1〜3で指定してください", 422)
        clean_note = _clean_optional_text(note, NOTE_MAX_LENGTH, "invalid_note", "メモ") or ""
        clean_id = _validate_id(todo_id) if todo_id and todo_id.strip() else f"todo-{uuid.uuid4().hex[:10]}"
        now_iso = current_jst_now().isoformat(timespec="seconds")

        with self._connect() as db:
            db.execute(
                """INSERT INTO manual_todos (id, title, due_date, priority, note, add_to_calendar, done, created_at, updated_at)
                   VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?)""",
                (clean_id, clean_title, clean_due, priority, clean_note, 1 if add_to_calendar else 0, now_iso, now_iso),
            )
            row = db.execute("SELECT * FROM manual_todos WHERE id = ?", (clean_id,)).fetchone()
            item = dict(row)
            item["done"] = bool(item["done"])
            item["add_to_calendar"] = bool(item["add_to_calendar"])

        if add_to_calendar and clean_due:
            self._sync_todo_calendar_entry(item)
        return item

    def _sync_todo_calendar_entry(self, todo: dict) -> None:
        due = todo.get("due_date")
        entry_id = f"deadline:todo:{todo['id']}"
        if not todo.get("add_to_calendar") or not due:
            self.delete(entry_id)
            return
        if len(due) == 10:
            start = f"{due}T09:00"
            end = f"{due}T10:00"
        else:
            start_dt = datetime.fromisoformat(due)
            start = start_dt.isoformat(timespec="minutes")
            end = (start_dt + timedelta(minutes=30)).isoformat(timespec="minutes")
        existing = self.get_entry(entry_id)
        if existing:
            self.edit(
                entry_id=entry_id,
                kind="deadline",
                title=todo["title"],
                start=start,
                end=end,
                note=todo.get("note") or None,
                completed=bool(todo.get("done")),
            )
        else:
            self.add(
                entry_id=entry_id,
                kind="deadline",
                title=todo["title"],
                start=start,
                end=end,
                source="hermes",
                source_ref=todo["id"],
                note=todo.get("note") or None,
                completed=bool(todo.get("done")),
            )

    def update_todo(
        self,
        todo_id: str,
        done: bool | None = None,
        title: str | None = None,
        due_date: str | None = None,
        priority: int | None = None,
        note: str | None = None,
        add_to_calendar: bool | None = None,
    ) -> dict:
        clean_id = _validate_id(todo_id)
        now_iso = current_jst_now().isoformat(timespec="seconds")
        with self._connect() as db:
            row = db.execute("SELECT * FROM manual_todos WHERE id = ?", (clean_id,)).fetchone()
            if not row:
                raise CalendarError("todo_not_found", "指定されたタスクが見つかりません", 404)
            new_title = title.strip() if isinstance(title, str) and title.strip() else row["title"]
            new_due = row["due_date"] if due_date is None else (_clean_optional_text(due_date, 32, "invalid_due_date", "期限"))
            if new_due is not None and not DATE_PATTERN.fullmatch(new_due):
                try:
                    new_due = timestamp(new_due)
                except ValueError:
                    raise CalendarError(
                        "invalid_due_date", "期限は YYYY-MM-DD または YYYY-MM-DDTHH:MM 形式で指定してください", 422
                    ) from None
            new_priority = row["priority"] if priority is None else priority
            if new_priority not in (1, 2, 3):
                raise CalendarError("invalid_priority", "優先度は1〜3で指定してください", 422)
            new_note = row["note"] if note is None else (_clean_optional_text(note, NOTE_MAX_LENGTH, "invalid_note", "メモ") or "")
            new_cal = row["add_to_calendar"] if add_to_calendar is None else (1 if add_to_calendar else 0)
            new_done = row["done"] if done is None else (1 if done else 0)
            db.execute(
                """UPDATE manual_todos SET title=?, due_date=?, priority=?, note=?,
                   add_to_calendar=?, done=?, updated_at=? WHERE id=?""",
                (new_title, new_due, new_priority, new_note, new_cal, new_done, now_iso, clean_id),
            )
            updated = db.execute("SELECT * FROM manual_todos WHERE id = ?", (clean_id,)).fetchone()
            item = dict(updated)
            item["done"] = bool(item["done"])
            item["add_to_calendar"] = bool(item["add_to_calendar"])

        self._sync_todo_calendar_entry(item)
        return item

    def delete_todo(self, todo_id: str) -> dict:
        clean_id = _validate_id(todo_id)
        with self._connect() as db:
            deleted = db.execute("DELETE FROM manual_todos WHERE id = ?", (clean_id,))
        self.delete(f"deadline:todo:{clean_id}")
        return {"id": clean_id, "deleted": bool(deleted.rowcount)}


def render_month(month: datetime, entries: list[dict]) -> str:
    weeks = []
    for week in pycalendar.Calendar(firstweekday=6).monthdatescalendar(month.year, month.month):
        cells = []
        for day in week:
            if day.month != month.month:
                cells.append("<td></td>")
                continue
            day_str = day.isoformat()
            items = []
            for entry in entries:
                if entry["start"][:10] <= day_str and entry["end"] > day_str + "T00:00":
                    start = entry["start"][11:] if entry["start"][:10] == day_str else "継続"
                    kind_label = {"shift": "勤務", "deadline": "締切"}.get(entry["kind"], "予定")
                    items.append(f'<li>{kind_label} {start} {escape(entry["title"])}</li>')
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
        cmd.add_argument("--workplace-id")
        cmd.add_argument("--transport-yen", type=int)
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
                workplace_id=args.workplace_id,
                transport_yen=args.transport_yen,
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
                workplace_id=args.workplace_id,
                transport_yen=args.transport_yen,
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
