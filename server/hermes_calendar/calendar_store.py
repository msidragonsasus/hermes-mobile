"""Personal Hermes calendar, shift payroll, and todo store. All times are local Japanese wall times."""

from __future__ import annotations

import argparse
import calendar as pycalendar
from contextlib import contextmanager
from functools import lru_cache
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
VALID_PAY_TYPES = ("hourly", "daily")
VALID_TRANSPORT_MODES = ("daily", "monthly")
VALID_PAYDAY_SHIFTS = ("none", "before", "after")
VALID_BONUS_MODES = ("percent", "yen")
VALID_COLOR_KEYS = ("primary", "info", "success", "warning", "error", "tertiary", "secondary", "neutral")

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
    ("is_one_off", "INTEGER NOT NULL DEFAULT 0"),
    ("pay_type", "TEXT"),
    ("daily_yen", "INTEGER"),
    ("payday_date", "TEXT"),
    ("color_key", "TEXT"),
    ("night_bonus_mode", "TEXT"),
    ("night_bonus_yen", "INTEGER"),
    ("night_start_minute", "INTEGER"),
    ("night_end_minute", "INTEGER"),
    ("overtime_bonus_mode", "TEXT"),
    ("overtime_bonus_yen", "INTEGER"),
    ("overtime_threshold_minutes", "INTEGER"),
    ("adjustments_json", "TEXT NOT NULL DEFAULT '[]'"),
)

WORKPLACE_EXTRA_COLUMNS = (
    ("break_rules_json", "TEXT NOT NULL DEFAULT '[]'"),
    ("pay_type", "TEXT NOT NULL DEFAULT 'hourly'"),
    ("daily_yen", "INTEGER"),
    ("transport_mode", "TEXT NOT NULL DEFAULT 'daily'"),
    ("transport_monthly_cap_yen", "INTEGER"),
    ("payday_month_offset", "INTEGER NOT NULL DEFAULT 1"),
    ("payday_day", "INTEGER NOT NULL DEFAULT 0"),
    ("payday_holiday_shift", "TEXT NOT NULL DEFAULT 'none'"),
    ("holiday_days_json", "TEXT NOT NULL DEFAULT '[5,6]'"),
    ("holiday_include_jp_holidays", "INTEGER NOT NULL DEFAULT 0"),
    ("night_start_minute", "INTEGER NOT NULL DEFAULT 1320"),
    ("night_end_minute", "INTEGER NOT NULL DEFAULT 300"),
    ("night_bonus_mode", "TEXT NOT NULL DEFAULT 'percent'"),
    ("night_bonus_yen", "INTEGER NOT NULL DEFAULT 0"),
    ("holiday_night_enabled", "INTEGER NOT NULL DEFAULT 0"),
    ("holiday_night_bonus_mode", "TEXT NOT NULL DEFAULT 'percent'"),
    ("holiday_night_multiplier", "REAL"),
    ("holiday_night_bonus_yen", "INTEGER"),
    ("overtime_bonus_mode", "TEXT NOT NULL DEFAULT 'percent'"),
    ("overtime_bonus_yen", "INTEGER NOT NULL DEFAULT 0"),
)

WAGE_RATE_EXTRA_COLUMNS = (
    ("pay_type", "TEXT"),
    ("daily_yen", "INTEGER"),
    ("transport_mode", "TEXT"),
    ("transport_monthly_cap_yen", "INTEGER"),
    ("overtime_threshold_minutes", "INTEGER"),
    ("overtime_bonus_mode", "TEXT"),
    ("overtime_bonus_yen", "INTEGER"),
    ("night_start_minute", "INTEGER"),
    ("night_end_minute", "INTEGER"),
    ("night_bonus_mode", "TEXT"),
    ("night_bonus_yen", "INTEGER"),
    ("holiday_days_json", "TEXT"),
    ("holiday_include_jp_holidays", "INTEGER"),
    ("holiday_night_enabled", "INTEGER"),
    ("holiday_night_bonus_mode", "TEXT"),
    ("holiday_night_multiplier", "REAL"),
    ("holiday_night_bonus_yen", "INTEGER"),
)


def _nth_weekday(year: int, month: int, weekday: int, nth: int) -> date:
    first = date(year, month, 1)
    offset = (weekday - first.weekday()) % 7
    return first + timedelta(days=offset + (nth - 1) * 7)


@lru_cache(maxsize=64)
def jp_holidays_for_year(year: int) -> frozenset[date]:
    """Return Japanese public holidays (including 振替休日 and 国民の休日) for a given year."""
    base: set[date] = {
        date(year, 1, 1),   # 元日
        date(year, 2, 11),  # 建国記念の日
        date(year, 4, 29),  # 昭和の日
        date(year, 5, 3),   # 憲法記念日
        date(year, 5, 4),   # みどりの日
        date(year, 5, 5),   # こどもの日
        date(year, 11, 3),  # 文化の日
        date(year, 11, 23), # 勤労感謝の日
    }
    if year >= 2020:
        base.add(date(year, 2, 23))  # 天皇誕生日
    # Happy Mondays (with 2020/2021 Tokyo Olympic shifts)
    base.add(_nth_weekday(year, 1, 0, 2) if year >= 2000 else date(year, 1, 15))
    if year == 2020:
        base.update({date(2020, 7, 23), date(2020, 7, 24), date(2020, 8, 10)})
    elif year == 2021:
        base.update({date(2021, 7, 22), date(2021, 7, 23), date(2021, 8, 8)})
    else:
        if year >= 2003:
            base.add(_nth_weekday(year, 7, 0, 3))
        elif year >= 1996:
            base.add(date(year, 7, 20))
        if year >= 2016:
            base.add(date(year, 8, 11))
        if year >= 2000:
            base.add(_nth_weekday(year, 10, 0, 2))
    if year >= 2003:
        base.add(_nth_weekday(year, 9, 0, 3))
    elif year >= 1966:
        base.add(date(year, 9, 15))
    # Equinoxes (accurate for 1980-2099)
    if 1980 <= year <= 2099:
        delta = year - 1980
        leap = delta // 4
        vernal_day = int(20.8431 + 0.242194 * delta - leap)
        autumn_day = int(23.2488 + 0.242194 * delta - leap)
        base.add(date(year, 3, vernal_day))
        base.add(date(year, 9, autumn_day))

    # 国民の休日 (non-holiday sandwiched by two base holidays)
    citizens = {
        d
        for ref in base
        for d in (ref + timedelta(days=1),)
        if d not in base and (d + timedelta(days=1)) in base
    }
    # 振替休日 (substitute Monday/next non-holiday weekday when base holiday falls on Sunday)
    substitute: set[date] = set()
    for ref in sorted(base):
        if ref.weekday() == 6:
            cand = ref + timedelta(days=1)
            while cand in base or cand in substitute or cand in citizens:
                cand += timedelta(days=1)
            substitute.add(cand)
    return frozenset(base | citizens | substitute)


def is_jp_holiday(target: date) -> bool:
    return target in jp_holidays_for_year(target.year)


def compute_payday_date(
    month_str: str,
    month_offset: int = 1,
    payday_day: int = 0,
    holiday_shift: str = "none",
) -> str:
    """Resolve the payday YYYY-MM-DD for a payroll month with offset and weekend/holiday adjustment."""
    parsed = _validate_month(month_str)
    total_months = parsed.year * 12 + (parsed.month - 1) + month_offset
    pay_year, pay_month = divmod(total_months, 12)
    pay_month += 1
    last_day = pycalendar.monthrange(pay_year, pay_month)[1]
    actual_day = last_day if payday_day <= 0 else min(payday_day, last_day)
    target = date(pay_year, pay_month, actual_day)
    if holiday_shift == "before":
        while target.weekday() >= 5 or is_jp_holiday(target):
            target -= timedelta(days=1)
    elif holiday_shift == "after":
        while target.weekday() >= 5 or is_jp_holiday(target):
            target += timedelta(days=1)
    return target.isoformat()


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
    if not (1.0 <= num <= 6.0):
        raise CalendarError(code, f"{label}は1.0〜6.0（+0%〜+500%）の範囲で指定してください", 422)
    return round(num, 3)


def _validate_choice(value: str | None, valid: tuple[str, ...], code: str, label: str, allow_none: bool = False) -> str | None:
    if value is None:
        if allow_none:
            return None
        raise CalendarError(code, f"{label}を指定してください", 422)
    if not isinstance(value, str) or value not in valid:
        raise CalendarError(code, f"{label}の値が不正です", 422)
    return value


def _validate_color_key(value: str | None, allow_none: bool = False) -> str | None:
    if value is None:
        return None if allow_none else "primary"
    if not isinstance(value, str):
        raise CalendarError("invalid_color_key", "表示色キーが不正です", 422)
    cleaned = value.strip()
    if not cleaned:
        return None if allow_none else "primary"
    return cleaned if cleaned in VALID_COLOR_KEYS else ("primary" if not allow_none else None)


def _validate_holiday_days(days: list[int] | None, allow_none: bool = False) -> list[int] | None:
    if days is None:
        return None if allow_none else [5, 6]
    if not isinstance(days, list):
        raise CalendarError("invalid_holiday_days", "休日曜日はリストで指定してください", 422)
    seen: set[int] = set()
    for d in days:
        if isinstance(d, bool) or not isinstance(d, int) or not (0 <= d <= 6):
            raise CalendarError("invalid_holiday_days", "休日曜日は0（月）〜6（日）で指定してください", 422)
        seen.add(d)
    return sorted(seen)


def _validate_minute_of_day(value: int | None, code: str, label: str, allow_none: bool = False) -> int | None:
    if value is None:
        if allow_none:
            return None
        raise CalendarError(code, f"{label}を指定してください", 422)
    if isinstance(value, bool) or not isinstance(value, int) or not (0 <= value <= 1440):
        raise CalendarError(code, f"{label}は0:00〜24:00の範囲で指定してください", 422)
    return 0 if value == 1440 else value


def _validate_payday_date(value: str | None) -> str | None:
    cleaned = _clean_optional_text(value, 16, "invalid_payday_date", "給料日")
    if cleaned is None:
        return None
    if not DATE_PATTERN.fullmatch(cleaned):
        raise CalendarError("invalid_payday_date", "給料日は YYYY-MM-DD 形式で指定してください", 422)
    try:
        return date.fromisoformat(cleaned).isoformat()
    except ValueError:
        raise CalendarError("invalid_payday_date", "有効な給料日を指定してください", 422) from None


def _validate_adjustments(items: list[dict] | None) -> list[dict]:
    if items is None:
        return []
    if not isinstance(items, list) or len(items) > 20:
        raise CalendarError("invalid_adjustments", "天引・手当は20件以内のリストで指定してください", 422)
    out: list[dict] = []
    for item in items:
        if not isinstance(item, dict):
            raise CalendarError("invalid_adjustments", "天引・手当の形式が不正です", 422)
        raw_label = item.get("label")
        if not isinstance(raw_label, str) or not raw_label.strip() or len(raw_label.strip()) > 60:
            raise CalendarError("invalid_adjustments", "天引・手当の項目名は1〜60文字で入力してください", 422)
        amt = item.get("amount_yen")
        if isinstance(amt, bool) or not isinstance(amt, int) or not (-10_000_000 <= amt <= 10_000_000):
            raise CalendarError("invalid_adjustments", "天引・手当の金額が範囲外です", 422)
        out.append({"label": raw_label.strip(), "amount_yen": amt})
    return out


def count_night_minutes(
    start: str,
    end: str,
    night_start_minute: int = 1320,
    night_end_minute: int = 300,
) -> int:
    """Count minutes overlapping the configured late-night window (default 22:00-05:00)."""
    start_dt = datetime.fromisoformat(start)
    end_dt = datetime.fromisoformat(end)
    if end_dt <= start_dt or night_start_minute == night_end_minute:
        return 0
    total = 0
    day_cursor = start_dt.replace(hour=0, minute=0, second=0, microsecond=0) - timedelta(days=1)
    limit = end_dt.replace(hour=0, minute=0, second=0, microsecond=0) + timedelta(days=1)
    start_delta = timedelta(minutes=night_start_minute)
    end_delta = (
        timedelta(minutes=1440 + night_end_minute)
        if night_start_minute > night_end_minute
        else timedelta(minutes=night_end_minute)
    )
    while day_cursor <= limit:
        win_start = day_cursor + start_delta
        win_end = day_cursor + end_delta
        lo = max(start_dt, win_start)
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
        pay_type = _validate_choice(item.get("pay_type"), VALID_PAY_TYPES, "invalid_pay_type", "給与形態", allow_none=True)
        daily_yen = _validate_non_negative_int(item.get("daily_yen"), "invalid_daily_yen", "日給")
        hourly = _validate_non_negative_int(
            item.get("hourly_yen"),
            "invalid_hourly_yen",
            "時給",
            allow_none=(pay_type == "daily"),
        )
        if hourly is None:
            hourly = 0
        ot_thresh = _validate_non_negative_int(
            item.get("overtime_threshold_minutes"), "invalid_overtime_threshold", "残業基準時間"
        )
        if ot_thresh is not None and not (1 <= ot_thresh <= 1440):
            raise CalendarError("invalid_overtime_threshold", "残業基準は1〜1440分で指定してください", 422)
        hd_days = _validate_holiday_days(item.get("holiday_days"), allow_none=True)
        raw_jp = item.get("holiday_include_jp_holidays")
        if raw_jp is not None and not isinstance(raw_jp, bool):
            raise CalendarError("invalid_holiday_flag", "祝日設定が不正です", 422)
        raw_hn = item.get("holiday_night_enabled")
        if raw_hn is not None and not isinstance(raw_hn, bool):
            raise CalendarError("invalid_holiday_night", "休日深夜設定が不正です", 422)

        result[start] = dict(
            effective_from=start,
            hourly_yen=hourly,
            pay_type=pay_type,
            daily_yen=daily_yen,
            transport_yen=_validate_non_negative_int(item.get("transport_yen"), "invalid_transport", "交通費"),
            transport_mode=_validate_choice(
                item.get("transport_mode"), VALID_TRANSPORT_MODES, "invalid_transport_mode", "交通費種別", allow_none=True
            ),
            transport_monthly_cap_yen=_validate_non_negative_int(
                item.get("transport_monthly_cap_yen"), "invalid_transport_cap", "交通費月額上限"
            ),
            night_multiplier=_validate_multiplier(item.get("night_multiplier"), "invalid_night_multiplier", "深夜倍率"),
            night_bonus_mode=_validate_choice(
                item.get("night_bonus_mode"), VALID_BONUS_MODES, "invalid_bonus_mode", "深夜加算形式", allow_none=True
            ),
            night_bonus_yen=_validate_non_negative_int(item.get("night_bonus_yen"), "invalid_night_bonus", "深夜加算額"),
            night_start_minute=_validate_minute_of_day(
                item.get("night_start_minute"), "invalid_night_window", "深夜開始時刻", allow_none=True
            ),
            night_end_minute=_validate_minute_of_day(
                item.get("night_end_minute"), "invalid_night_window", "深夜終了時刻", allow_none=True
            ),
            overtime_threshold_minutes=ot_thresh,
            overtime_multiplier=_validate_multiplier(item.get("overtime_multiplier"), "invalid_overtime_multiplier", "残業倍率"),
            overtime_bonus_mode=_validate_choice(
                item.get("overtime_bonus_mode"), VALID_BONUS_MODES, "invalid_bonus_mode", "残業加算形式", allow_none=True
            ),
            overtime_bonus_yen=_validate_non_negative_int(
                item.get("overtime_bonus_yen"), "invalid_overtime_bonus", "残業加算額"
            ),
            weekend_bonus_yen=_validate_non_negative_int(item.get("weekend_bonus_yen"), "invalid_weekend_bonus", "休日加算"),
            holiday_days_json=json.dumps(hd_days) if hd_days is not None else None,
            holiday_include_jp_holidays=(1 if raw_jp else 0) if raw_jp is not None else None,
            holiday_night_enabled=(1 if raw_hn else 0) if raw_hn is not None else None,
            holiday_night_bonus_mode=_validate_choice(
                item.get("holiday_night_bonus_mode"), VALID_BONUS_MODES, "invalid_bonus_mode", "休日深夜形式", allow_none=True
            ),
            holiday_night_multiplier=_validate_multiplier(
                item.get("holiday_night_multiplier"), "invalid_holiday_night", "休日深夜倍率"
            ),
            holiday_night_bonus_yen=_validate_non_negative_int(
                item.get("holiday_night_bonus_yen"), "invalid_holiday_night", "休日深夜加算額"
            ),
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
    defaults = (
        ("pay_type", "hourly"),
        ("hourly_yen", 0),
        ("daily_yen", None),
        ("night_multiplier", 1.25),
        ("night_bonus_mode", "percent"),
        ("night_bonus_yen", 0),
        ("night_start_minute", 1320),
        ("night_end_minute", 300),
        ("overtime_multiplier", 1.25),
        ("overtime_threshold_minutes", 480),
        ("overtime_bonus_mode", "percent"),
        ("overtime_bonus_yen", 0),
        ("weekend_bonus_yen", 0),
        ("holiday_days", [5, 6]),
        ("holiday_include_jp_holidays", False),
        ("holiday_night_enabled", False),
        ("holiday_night_bonus_mode", "percent"),
        ("holiday_night_multiplier", None),
        ("holiday_night_bonus_yen", None),
        ("transport_yen", 0),
        ("transport_mode", "daily"),
        ("transport_monthly_cap_yen", None),
    )
    for key, default in defaults:
        if key in tier and tier[key] is not None:
            result[key] = tier[key]
        else:
            val = workplace.get(key, default)
            result[key] = default if val is None and key in ("pay_type", "night_bonus_mode", "overtime_bonus_mode", "transport_mode", "holiday_night_bonus_mode", "holiday_days") else val
    return result


def resolve_default_break_minutes(workplace: dict, shift_minutes: int) -> int:
    if not workplace.get("break_rules"):
        return int(workplace.get("default_break_minutes") or 0)
    match = max((rule for rule in workplace["break_rules"] if rule["min_shift_minutes"] <= shift_minutes),
                key=lambda rule: rule["min_shift_minutes"], default={})
    return match.get("break_minutes", 0)


def _parse_adjustments(raw_val, raw_json: str | None = None) -> list[dict]:
    if isinstance(raw_val, list):
        return raw_val
    if isinstance(raw_json, str) and raw_json.strip():
        try:
            parsed = json.loads(raw_json)
            if isinstance(parsed, list):
                return parsed
        except json.JSONDecodeError:
            pass
    return []


def _is_shift_holiday(start_iso: str, holiday_days: list[int], include_jp_holidays: bool) -> bool:
    start_d = datetime.fromisoformat(start_iso).date()
    if start_d.weekday() in holiday_days:
        return True
    return bool(include_jp_holidays and is_jp_holiday(start_d))


def compute_shift_pay(entry: dict, workplace: dict | None = None) -> dict:
    """Compute paid minutes, hourly/daily pay, allowances, adjustments, and transport for a shift."""
    total_minutes = duration(entry["start"], entry["end"])
    break_minutes = int(entry.get("break_minutes") or 0)
    paid_minutes = max(0, total_minutes - break_minutes)

    rate = resolve_workplace_rate(workplace, entry["start"]) if workplace is not None else {}
    is_one_off = bool(entry.get("is_one_off"))
    pay_type = entry.get("pay_type") or rate.get("pay_type") or "hourly"
    adjustments = _parse_adjustments(entry.get("adjustments"), entry.get("adjustments_json"))
    adjustments_yen = sum(int(a.get("amount_yen") or 0) for a in adjustments if isinstance(a, dict))

    night_start_min = (
        int(entry["night_start_minute"])
        if entry.get("night_start_minute") is not None
        else int(rate.get("night_start_minute", 1320))
    )
    night_end_min = (
        int(entry["night_end_minute"])
        if entry.get("night_end_minute") is not None
        else int(rate.get("night_end_minute", 300))
    )

    raw_night = count_night_minutes(entry["start"], entry["end"], night_start_min, night_end_min)
    raw_day = max(0, total_minutes - raw_night)
    # Standard daytime-first break deduction
    rem_break = max(0, break_minutes - raw_day)
    paid_night = max(0, raw_night - rem_break)
    paid_regular = max(0, paid_minutes - paid_night)

    has_advanced_rules = (
        workplace is not None
        or is_one_off
        or pay_type == "daily"
        or entry.get("night_multiplier") is not None
        or entry.get("night_bonus_mode") is not None
        or entry.get("night_bonus_yen") is not None
        or entry.get("overtime_multiplier") is not None
        or entry.get("overtime_bonus_mode") is not None
        or entry.get("overtime_bonus_yen") is not None
        or entry.get("overtime_threshold_minutes") is not None
        or entry.get("weekend_bonus_yen") is not None
        or entry.get("transport_yen") is not None
        or bool(adjustments)
    )

    hourly = entry.get("hourly_yen")
    if hourly is None and workplace is not None:
        hourly = rate["hourly_yen"]
    daily = entry.get("daily_yen")
    if daily is None and workplace is not None:
        daily = rate.get("daily_yen")

    result: dict = {
        "pay_type": pay_type,
        "paid_minutes": paid_minutes,
        "regular_minutes": paid_regular,
        "night_minutes": paid_night,
        "overtime_minutes": 0,
        "adjustments_yen": adjustments_yen,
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

    if entry.get("transport_yen") is not None:
        transport = int(entry["transport_yen"])
    elif workplace is not None:
        transport = 0 if rate.get("transport_mode") == "monthly" else int(rate.get("transport_yen") or 0)
    else:
        transport = 0
    result["effective_transport_yen"] = transport

    holiday_days = rate.get("holiday_days", [5, 6]) if workplace is not None else [5, 6]
    include_jp = bool(rate.get("holiday_include_jp_holidays", False)) if workplace is not None else False
    is_holiday = _is_shift_holiday(entry["start"], holiday_days, include_jp)
    weekend_bonus = (
        int(entry["weekend_bonus_yen"])
        if entry.get("weekend_bonus_yen") is not None
        else int(rate.get("weekend_bonus_yen", 0))
        if workplace is not None
        else 0
    )

    if pay_type == "daily":
        if daily is not None:
            weekend_bonus_total_yen = weekend_bonus if (is_holiday and weekend_bonus > 0) else 0
            base_yen = int(daily)
            wage_only = base_yen + weekend_bonus_total_yen + adjustments_yen
            result["base_yen"] = base_yen
            result["night_bonus_yen"] = 0
            result["overtime_bonus_yen"] = 0
            result["weekend_bonus_total_yen"] = weekend_bonus_total_yen
            result["wage_only_yen"] = wage_only
            result["estimated_yen"] = wage_only + transport
        return result

    night_mode = entry.get("night_bonus_mode") or rate.get("night_bonus_mode") or "percent"
    night_mult = (
        float(entry["night_multiplier"])
        if entry.get("night_multiplier") is not None
        else float(rate.get("night_multiplier", 1.0))
        if workplace is not None
        else 1.0
    )
    night_yen_rate = (
        int(entry["night_bonus_yen"])
        if entry.get("night_bonus_yen") is not None
        else int(rate.get("night_bonus_yen", 0))
        if workplace is not None
        else 0
    )

    ot_threshold = (
        int(entry["overtime_threshold_minutes"])
        if entry.get("overtime_threshold_minutes") is not None
        else int(rate.get("overtime_threshold_minutes", 480))
        if workplace is not None
        else 480
    )
    ot_mode = entry.get("overtime_bonus_mode") or rate.get("overtime_bonus_mode") or "percent"
    ot_mult = (
        float(entry["overtime_multiplier"])
        if entry.get("overtime_multiplier") is not None
        else float(rate.get("overtime_multiplier", 1.0))
        if workplace is not None
        else 1.0
    )
    ot_yen_rate = (
        int(entry["overtime_bonus_yen"])
        if entry.get("overtime_bonus_yen") is not None
        else int(rate.get("overtime_bonus_yen", 0))
        if workplace is not None
        else 0
    )
    ot_active = (ot_yen_rate > 0) if ot_mode == "yen" else (ot_mult > 1.0)
    overtime_minutes = max(0, paid_minutes - ot_threshold) if ot_active else 0
    result["overtime_minutes"] = overtime_minutes

    if hourly is not None:
        base_yen = paid_minutes * hourly // 60
        has_entry_night_override = (
            entry.get("night_multiplier") is not None
            or entry.get("night_bonus_mode") is not None
            or entry.get("night_bonus_yen") is not None
        )
        hn_enabled = (
            workplace is not None
            and not is_one_off
            and not has_entry_night_override
            and bool(rate.get("holiday_night_enabled", False))
        )
        if is_holiday and hn_enabled and paid_night > 0:
            hn_mode = rate.get("holiday_night_bonus_mode") or "percent"
            if hn_mode == "yen":
                hn_yen_rate = max(0, int(rate.get("holiday_night_bonus_yen") or 0))
                night_bonus_yen = round(paid_night * hn_yen_rate / 60)
            else:
                hn_mult = float(rate.get("holiday_night_multiplier") or night_mult)
                night_bonus_yen = round(paid_night * (hourly + weekend_bonus) * max(0.0, hn_mult - 1.0) / 60)
        elif night_mode == "yen":
            night_bonus_yen = round(paid_night * max(0, night_yen_rate) / 60)
        else:
            night_bonus_yen = round(paid_night * hourly * max(0.0, night_mult - 1.0) / 60)

        if ot_mode == "yen":
            overtime_bonus_yen = round(overtime_minutes * max(0, ot_yen_rate) / 60)
        else:
            overtime_bonus_yen = round(overtime_minutes * hourly * max(0.0, ot_mult - 1.0) / 60)

        weekend_bonus_total_yen = (paid_minutes * weekend_bonus // 60) if (is_holiday and weekend_bonus > 0) else 0
        wage_only = base_yen + night_bonus_yen + overtime_bonus_yen + weekend_bonus_total_yen + adjustments_yen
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
    is_one_off: bool = False,
    pay_type: str | None = None,
    daily_yen: int | None = None,
    payday_date: str | None = None,
    color_key: str | None = None,
    night_bonus_mode: str | None = None,
    night_bonus_yen: int | None = None,
    night_start_minute: int | None = None,
    night_end_minute: int | None = None,
    overtime_bonus_mode: str | None = None,
    overtime_bonus_yen: int | None = None,
    overtime_threshold_minutes: int | None = None,
    adjustments: list[dict] | None = None,
) -> dict:
    clean_id = _validate_id(entry_id)
    if kind not in KINDS:
        raise CalendarError("invalid_kind", "種別は shift / event / deadline のいずれかを指定してください", 422)
    if not isinstance(title, str):
        raise CalendarError("invalid_title", "件名は文字列で指定してください", 422)
    stripped_title = title.strip()
    if is_one_off and kind == "shift" and not stripped_title:
        clean_title = "単発バイト"
    elif not stripped_title or len(stripped_title) > TITLE_MAX_LENGTH:
        raise CalendarError("invalid_title", "件名を1〜200文字で指定してください", 422)
    else:
        clean_title = stripped_title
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
    clean_one_off = bool(is_one_off)
    if isinstance(is_one_off, bool) is False:
        raise CalendarError("invalid_one_off", "単発フラグが不正です", 422)
    if clean_one_off and clean_wp is not None:
        raise CalendarError("invalid_one_off", "単発バイトには常設の勤務先を指定できません", 422)

    clean_pay_type = _validate_choice(pay_type, VALID_PAY_TYPES, "invalid_pay_type", "給与形態", allow_none=True)
    clean_daily = _validate_non_negative_int(daily_yen, "invalid_daily_yen", "日給")
    clean_payday = _validate_payday_date(payday_date)
    clean_color = _validate_color_key(color_key, allow_none=True)
    clean_night_mode = _validate_choice(night_bonus_mode, VALID_BONUS_MODES, "invalid_bonus_mode", "深夜加算形式", allow_none=True)
    clean_night_yen = _validate_non_negative_int(night_bonus_yen, "invalid_night_bonus", "深夜加算額")
    clean_night_start = _validate_minute_of_day(night_start_minute, "invalid_night_window", "深夜開始時刻", allow_none=True)
    clean_night_end = _validate_minute_of_day(night_end_minute, "invalid_night_window", "深夜終了時刻", allow_none=True)
    clean_ot_mode = _validate_choice(overtime_bonus_mode, VALID_BONUS_MODES, "invalid_bonus_mode", "残業加算形式", allow_none=True)
    clean_ot_yen = _validate_non_negative_int(overtime_bonus_yen, "invalid_overtime_bonus", "残業加算額")
    clean_ot_thresh = _validate_non_negative_int(overtime_threshold_minutes, "invalid_overtime_threshold", "残業基準時間")
    if clean_ot_thresh is not None and not (1 <= clean_ot_thresh <= 1440):
        raise CalendarError("invalid_overtime_threshold", "残業基準は1〜1440分で指定してください", 422)
    clean_adjustments = _validate_adjustments(adjustments)

    if kind != "shift" and (
        break_minutes
        or hourly_yen is not None
        or clean_wp is not None
        or clean_transport is not None
        or clean_night is not None
        or clean_ot is not None
        or clean_weekend is not None
        or clean_one_off
        or clean_pay_type is not None
        or clean_daily is not None
        or clean_payday is not None
        or clean_night_mode is not None
        or clean_night_yen is not None
        or clean_night_start is not None
        or clean_night_end is not None
        or clean_ot_mode is not None
        or clean_ot_yen is not None
        or clean_ot_thresh is not None
        or clean_adjustments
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
        "is_one_off": 1 if clean_one_off else 0,
        "pay_type": clean_pay_type,
        "daily_yen": clean_daily,
        "payday_date": clean_payday,
        "color_key": clean_color,
        "night_bonus_mode": clean_night_mode,
        "night_bonus_yen": clean_night_yen,
        "night_start_minute": clean_night_start,
        "night_end_minute": clean_night_end,
        "overtime_bonus_mode": clean_ot_mode,
        "overtime_bonus_yen": clean_ot_yen,
        "overtime_threshold_minutes": clean_ot_thresh,
        "adjustments_json": json.dumps(clean_adjustments, ensure_ascii=False),
    }


def _format_wage_rate_row(raw_rate: dict) -> dict:
    item = dict(raw_rate)
    raw_hd = item.pop("holiday_days_json", None)
    if isinstance(raw_hd, str) and raw_hd.strip():
        try:
            item["holiday_days"] = json.loads(raw_hd)
        except json.JSONDecodeError:
            item["holiday_days"] = None
    else:
        item["holiday_days"] = None
    if item.get("holiday_include_jp_holidays") is not None:
        item["holiday_include_jp_holidays"] = bool(item["holiday_include_jp_holidays"])
    if item.get("holiday_night_enabled") is not None:
        item["holiday_night_enabled"] = bool(item["holiday_night_enabled"])
    return item


def _format_workplace_row(row: sqlite3.Row, rates: list[dict]) -> dict:
    item = dict(row)
    item["archived"] = bool(item.get("archived"))
    item["wage_rates"] = [_format_wage_rate_row(r) for r in rates]
    item["break_rules"] = json.loads(item.pop("break_rules_json", "[]") or "[]")
    raw_hd = item.pop("holiday_days_json", "[5,6]")
    try:
        item["holiday_days"] = json.loads(raw_hd) if raw_hd else [5, 6]
    except json.JSONDecodeError:
        item["holiday_days"] = [5, 6]
    item["holiday_include_jp_holidays"] = bool(item.get("holiday_include_jp_holidays"))
    item["holiday_night_enabled"] = bool(item.get("holiday_night_enabled"))
    resolved_now = resolve_workplace_rate(item, current_jst_date())
    item["current_hourly_yen"] = resolved_now["hourly_yen"]
    item["current_pay_type"] = resolved_now["pay_type"]
    item["current_daily_yen"] = resolved_now["daily_yen"]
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
    if raw.get("is_one_off"):
        entry["is_one_off"] = True
    if raw.get("payday_date"):
        entry["payday_date"] = raw["payday_date"]
    resolved_color = raw.get("color_key") or (wp.get("color_key") if wp else None)
    if resolved_color and resolved_color != "primary":
        entry["color_key"] = resolved_color
    for raw_key, out_key in (
        ("night_bonus_mode", "night_bonus_mode"),
        ("night_bonus_yen", "night_bonus_yen_rate"),
        ("night_start_minute", "night_start_minute"),
        ("night_end_minute", "night_end_minute"),
        ("overtime_bonus_mode", "overtime_bonus_mode"),
        ("overtime_bonus_yen", "overtime_bonus_yen_rate"),
        ("overtime_threshold_minutes", "overtime_threshold_minutes"),
    ):
        if raw.get(raw_key) is not None:
            entry[out_key] = raw[raw_key]
    adjustments = _parse_adjustments(None, raw.get("adjustments_json"))
    if adjustments:
        entry["adjustments"] = adjustments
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
        entry["pay_type"] = pay["pay_type"]
        entry["paid_minutes"] = pay["paid_minutes"]
        if pay.get("adjustments_yen"):
            entry["adjustments_yen"] = pay["adjustments_yen"]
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
        resolved_rate = resolve_workplace_rate(wp, raw["start"]) if wp is not None else {}
        if pay["pay_type"] == "daily":
            daily_val = raw.get("daily_yen")
            entry["daily_yen_is_override"] = daily_val is not None
            if daily_val is None and wp is not None:
                daily_val = resolved_rate.get("daily_yen")
            if daily_val is not None:
                entry["daily_yen"] = daily_val
        elif entry["hourly_yen"] is None and wp is not None:
            entry["hourly_yen"] = resolved_rate["hourly_yen"]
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
        wp_cols = {row[1] for row in db.execute("PRAGMA table_info(workplaces)").fetchall()}
        for col_name, col_def in WORKPLACE_EXTRA_COLUMNS:
            if col_name not in wp_cols:
                db.execute(f"ALTER TABLE workplaces ADD COLUMN {col_name} {col_def}")
        db.execute("""CREATE TABLE IF NOT EXISTS workplace_wage_rates (
            id TEXT PRIMARY KEY, workplace_id TEXT NOT NULL, effective_from TEXT NOT NULL,
            hourly_yen INTEGER NOT NULL, night_multiplier REAL, overtime_multiplier REAL,
            weekend_bonus_yen INTEGER, transport_yen INTEGER, note TEXT NOT NULL DEFAULT '',
            UNIQUE(workplace_id, effective_from)
        )""")
        rate_cols = {row[1] for row in db.execute("PRAGMA table_info(workplace_wage_rates)").fetchall()}
        for col_name, col_def in WAGE_RATE_EXTRA_COLUMNS:
            if col_name not in rate_cols:
                db.execute(f"ALTER TABLE workplace_wage_rates ADD COLUMN {col_name} {col_def}")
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
        hourly_yen: int = 0,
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
        pay_type: str = "hourly",
        daily_yen: int | None = None,
        transport_mode: str = "daily",
        transport_monthly_cap_yen: int | None = None,
        payday_month_offset: int = 1,
        payday_day: int = 0,
        payday_holiday_shift: str = "none",
        holiday_days: list[int] | None = None,
        holiday_include_jp_holidays: bool = False,
        night_start_minute: int = 1320,
        night_end_minute: int = 300,
        night_bonus_mode: str = "percent",
        night_bonus_yen: int = 0,
        holiday_night_enabled: bool = False,
        holiday_night_bonus_mode: str = "percent",
        holiday_night_multiplier: float | None = None,
        holiday_night_bonus_yen: int | None = None,
        overtime_bonus_mode: str = "percent",
        overtime_bonus_yen: int = 0,
    ) -> dict:
        clean_id = _validate_id(workplace_id) if workplace_id and workplace_id.strip() else f"wp-{uuid.uuid4().hex[:10]}"
        if not isinstance(name, str) or not name.strip() or len(name.strip()) > 80:
            raise CalendarError("invalid_name", "勤務先名は1〜80文字で指定してください", 422)
        clean_name = name.strip()
        clean_pay_type = _validate_choice(pay_type, VALID_PAY_TYPES, "invalid_pay_type", "給与形態")
        clean_hourly = _validate_non_negative_int(hourly_yen, "invalid_hourly_yen", "基本時給", allow_none=False)
        clean_daily = _validate_non_negative_int(
            daily_yen,
            "invalid_daily_yen",
            "基本日給",
            allow_none=(clean_pay_type != "daily"),
        )
        clean_night = _validate_multiplier(night_multiplier, "invalid_night_multiplier", "深夜倍率")
        if clean_night is None:
            clean_night = 1.25
        clean_ot = _validate_multiplier(overtime_multiplier, "invalid_overtime_multiplier", "残業倍率")
        if clean_ot is None:
            clean_ot = 1.25
        clean_ot_thresh = _validate_non_negative_int(
            overtime_threshold_minutes, "invalid_overtime_threshold", "残業基準時間", allow_none=False
        )
        if not 1 <= clean_ot_thresh <= 1440:
            raise CalendarError("invalid_overtime_threshold", "残業基準は1〜1440分で指定してください", 422)
        rates = _validated_wage_rates(wage_rates) if wage_rates is not None else None
        rules = _validated_break_rules(break_rules) if break_rules is not None else None
        clean_weekend = _validate_non_negative_int(weekend_bonus_yen, "invalid_weekend_bonus", "休日加算", allow_none=False)
        clean_transport = _validate_non_negative_int(transport_yen, "invalid_transport", "交通費", allow_none=False)
        clean_transport_mode = _validate_choice(transport_mode, VALID_TRANSPORT_MODES, "invalid_transport_mode", "交通費種別")
        clean_transport_cap = _validate_non_negative_int(
            transport_monthly_cap_yen, "invalid_transport_cap", "交通費月額上限"
        )
        if clean_transport_mode != "daily":
            clean_transport_cap = None
        clean_break = _validate_non_negative_int(default_break_minutes, "invalid_break", "標準休憩", allow_none=False)
        if isinstance(cutoff_day, bool) or not isinstance(cutoff_day, int) or not (0 <= cutoff_day <= 28):
            raise CalendarError("invalid_cutoff_day", "締め日は0（末日）または1〜28で指定してください", 422)
        if isinstance(payday_month_offset, bool) or not isinstance(payday_month_offset, int) or payday_month_offset not in (0, 1, 2):
            raise CalendarError("invalid_payday", "給料日の支払月は当月/翌月/翌々月から選択してください", 422)
        if isinstance(payday_day, bool) or not isinstance(payday_day, int) or not (0 <= payday_day <= 31):
            raise CalendarError("invalid_payday", "給料日は0（末日）または1〜31で指定してください", 422)
        clean_payday_shift = _validate_choice(
            payday_holiday_shift, VALID_PAYDAY_SHIFTS, "invalid_payday_shift", "土日祝の調整"
        )
        clean_holiday_days = _validate_holiday_days(holiday_days, allow_none=False)
        clean_night_start = _validate_minute_of_day(night_start_minute, "invalid_night_window", "深夜開始時刻")
        clean_night_end = _validate_minute_of_day(night_end_minute, "invalid_night_window", "深夜終了時刻")
        clean_night_mode = _validate_choice(night_bonus_mode, VALID_BONUS_MODES, "invalid_bonus_mode", "深夜加算形式")
        clean_night_yen = _validate_non_negative_int(night_bonus_yen, "invalid_night_bonus", "深夜加算額", allow_none=False)
        clean_hn_mode = _validate_choice(
            holiday_night_bonus_mode, VALID_BONUS_MODES, "invalid_bonus_mode", "休日深夜形式"
        )
        clean_hn_mult = _validate_multiplier(holiday_night_multiplier, "invalid_holiday_night", "休日深夜倍率")
        clean_hn_yen = _validate_non_negative_int(holiday_night_bonus_yen, "invalid_holiday_night", "休日深夜加算額")
        clean_ot_mode = _validate_choice(overtime_bonus_mode, VALID_BONUS_MODES, "invalid_bonus_mode", "残業加算形式")
        clean_ot_yen = _validate_non_negative_int(overtime_bonus_yen, "invalid_overtime_bonus", "残業加算額", allow_none=False)
        clean_color = _validate_color_key(color_key) or "primary"
        now_iso = current_jst_now().isoformat(timespec="seconds")
        with self._connect() as db:
            existing = db.execute("SELECT created_at FROM workplaces WHERE id = ?", (clean_id,)).fetchone()
            created_at = existing["created_at"] if existing else now_iso
            db.execute(
                """INSERT INTO workplaces (
                    id, name, hourly_yen, night_multiplier, overtime_multiplier,
                    overtime_threshold_minutes, weekend_bonus_yen, transport_yen,
                    default_break_minutes, cutoff_day, color_key, archived, created_at, updated_at,
                    pay_type, daily_yen, transport_mode, transport_monthly_cap_yen,
                    payday_month_offset, payday_day, payday_holiday_shift,
                    holiday_days_json, holiday_include_jp_holidays,
                    night_start_minute, night_end_minute, night_bonus_mode, night_bonus_yen,
                    holiday_night_enabled, holiday_night_bonus_mode, holiday_night_multiplier, holiday_night_bonus_yen,
                    overtime_bonus_mode, overtime_bonus_yen
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    name=excluded.name, hourly_yen=excluded.hourly_yen,
                    night_multiplier=excluded.night_multiplier,
                    overtime_multiplier=excluded.overtime_multiplier,
                    overtime_threshold_minutes=excluded.overtime_threshold_minutes,
                    weekend_bonus_yen=excluded.weekend_bonus_yen,
                    transport_yen=excluded.transport_yen,
                    default_break_minutes=excluded.default_break_minutes,
                    cutoff_day=excluded.cutoff_day, color_key=excluded.color_key,
                    archived=excluded.archived, updated_at=excluded.updated_at,
                    pay_type=excluded.pay_type, daily_yen=excluded.daily_yen,
                    transport_mode=excluded.transport_mode,
                    transport_monthly_cap_yen=excluded.transport_monthly_cap_yen,
                    payday_month_offset=excluded.payday_month_offset,
                    payday_day=excluded.payday_day,
                    payday_holiday_shift=excluded.payday_holiday_shift,
                    holiday_days_json=excluded.holiday_days_json,
                    holiday_include_jp_holidays=excluded.holiday_include_jp_holidays,
                    night_start_minute=excluded.night_start_minute,
                    night_end_minute=excluded.night_end_minute,
                    night_bonus_mode=excluded.night_bonus_mode,
                    night_bonus_yen=excluded.night_bonus_yen,
                    holiday_night_enabled=excluded.holiday_night_enabled,
                    holiday_night_bonus_mode=excluded.holiday_night_bonus_mode,
                    holiday_night_multiplier=excluded.holiday_night_multiplier,
                    holiday_night_bonus_yen=excluded.holiday_night_bonus_yen,
                    overtime_bonus_mode=excluded.overtime_bonus_mode,
                    overtime_bonus_yen=excluded.overtime_bonus_yen""",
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
                    clean_pay_type,
                    clean_daily,
                    clean_transport_mode,
                    clean_transport_cap,
                    payday_month_offset,
                    payday_day,
                    clean_payday_shift,
                    json.dumps(clean_holiday_days),
                    1 if holiday_include_jp_holidays else 0,
                    clean_night_start,
                    clean_night_end,
                    clean_night_mode,
                    clean_night_yen,
                    1 if holiday_night_enabled else 0,
                    clean_hn_mode,
                    clean_hn_mult,
                    clean_hn_yen,
                    clean_ot_mode,
                    clean_ot_yen,
                ),
            )
            if rules is not None:
                db.execute("UPDATE workplaces SET break_rules_json=? WHERE id=?", (json.dumps(rules), clean_id))
            if rates is not None:
                db.execute("DELETE FROM workplace_wage_rates WHERE workplace_id=?", (clean_id,))
                db.executemany(
                    """INSERT INTO workplace_wage_rates (
                        id, workplace_id, effective_from, hourly_yen, night_multiplier, overtime_multiplier,
                        weekend_bonus_yen, transport_yen, note,
                        pay_type, daily_yen, transport_mode, transport_monthly_cap_yen,
                        overtime_threshold_minutes, overtime_bonus_mode, overtime_bonus_yen,
                        night_start_minute, night_end_minute, night_bonus_mode, night_bonus_yen,
                        holiday_days_json, holiday_include_jp_holidays,
                        holiday_night_enabled, holiday_night_bonus_mode, holiday_night_multiplier, holiday_night_bonus_yen
                    ) VALUES (
                        :id, :workplace_id, :effective_from, :hourly_yen, :night_multiplier, :overtime_multiplier,
                        :weekend_bonus_yen, :transport_yen, :note,
                        :pay_type, :daily_yen, :transport_mode, :transport_monthly_cap_yen,
                        :overtime_threshold_minutes, :overtime_bonus_mode, :overtime_bonus_yen,
                        :night_start_minute, :night_end_minute, :night_bonus_mode, :night_bonus_yen,
                        :holiday_days_json, :holiday_include_jp_holidays,
                        :holiday_night_enabled, :holiday_night_bonus_mode, :holiday_night_multiplier, :holiday_night_bonus_yen
                    )""",
                    [dict(rate, id=uuid.uuid4().hex, workplace_id=clean_id) for rate in rates],
                )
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
        is_one_off: bool = False,
        pay_type: str | None = None,
        daily_yen: int | None = None,
        payday_date: str | None = None,
        color_key: str | None = None,
        night_bonus_mode: str | None = None,
        night_bonus_yen: int | None = None,
        night_start_minute: int | None = None,
        night_end_minute: int | None = None,
        overtime_bonus_mode: str | None = None,
        overtime_bonus_yen: int | None = None,
        overtime_threshold_minutes: int | None = None,
        adjustments: list[dict] | None = None,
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
            is_one_off=is_one_off,
            pay_type=pay_type,
            daily_yen=daily_yen,
            payday_date=payday_date,
            color_key=color_key,
            night_bonus_mode=night_bonus_mode,
            night_bonus_yen=night_bonus_yen,
            night_start_minute=night_start_minute,
            night_end_minute=night_end_minute,
            overtime_bonus_mode=overtime_bonus_mode,
            overtime_bonus_yen=overtime_bonus_yen,
            overtime_threshold_minutes=overtime_threshold_minutes,
            adjustments=adjustments,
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
                "is_one_off",
                "pay_type",
                "daily_yen",
                "payday_date",
                "color_key",
                "night_bonus_mode",
                "night_bonus_yen",
                "night_start_minute",
                "night_end_minute",
                "overtime_bonus_mode",
                "overtime_bonus_yen",
                "overtime_threshold_minutes",
                "adjustments_json",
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
        is_one_off: bool = False,
        pay_type: str | None = None,
        daily_yen: int | None = None,
        payday_date: str | None = None,
        color_key: str | None = None,
        night_bonus_mode: str | None = None,
        night_bonus_yen: int | None = None,
        night_start_minute: int | None = None,
        night_end_minute: int | None = None,
        overtime_bonus_mode: str | None = None,
        overtime_bonus_yen: int | None = None,
        overtime_threshold_minutes: int | None = None,
        adjustments: list[dict] | None = None,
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
            is_one_off=is_one_off,
            pay_type=pay_type,
            daily_yen=daily_yen,
            payday_date=payday_date,
            color_key=color_key,
            night_bonus_mode=night_bonus_mode,
            night_bonus_yen=night_bonus_yen,
            night_start_minute=night_start_minute,
            night_end_minute=night_end_minute,
            overtime_bonus_mode=overtime_bonus_mode,
            overtime_bonus_yen=overtime_bonus_yen,
            overtime_threshold_minutes=overtime_threshold_minutes,
            adjustments=adjustments,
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
                    url=?, note=?, completed=?,
                    is_one_off=?, pay_type=?, daily_yen=?, payday_date=?, color_key=?,
                    night_bonus_mode=?, night_bonus_yen=?, night_start_minute=?, night_end_minute=?,
                    overtime_bonus_mode=?, overtime_bonus_yen=?, overtime_threshold_minutes=?,
                    adjustments_json=?
                    WHERE id=?""",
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
                    data["is_one_off"],
                    data["pay_type"],
                    data["daily_yen"],
                    data["payday_date"],
                    data["color_key"],
                    data["night_bonus_mode"],
                    data["night_bonus_yen"],
                    data["night_start_minute"],
                    data["night_end_minute"],
                    data["overtime_bonus_mode"],
                    data["overtime_bonus_yen"],
                    data["overtime_threshold_minutes"],
                    data["adjustments_json"],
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
        parsed_month = _validate_month(target_month)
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

        last_day = pycalendar.monthrange(parsed_month.year, parsed_month.month)[1]
        cal_lower = parsed_month.strftime("%Y-%m-01T00:00")
        cal_upper = parsed_month.strftime(f"%Y-%m-{last_day:02d}T23:59")
        calendar_shifts = [s for s in all_shifts if s["start"] <= cal_upper and s["end"] > cal_lower]

        # Group shifts for the requested month (calendar month vs per-workplace cutoff period)
        by_wp: dict[str, dict] = {}
        one_off_paydays: set[str] = set()
        month_shifts: list[dict] = []

        for shift in all_shifts:
            is_one_off = bool(shift.get("is_one_off"))
            wp_id = "" if is_one_off else (shift.get("workplace_id") or "")
            wp = workplaces.get(wp_id) if wp_id else None
            start_day = shift["start"][:10]
            if effective_mode == "cutoff" and wp and wp["cutoff_day"] > 0:
                lo_day, hi_day = cutoff_period_bounds(target_month, wp["cutoff_day"])
                in_period = lo_day <= start_day <= hi_day
            else:
                in_period = shift["start"][:7] == target_month
            if not in_period:
                continue
            month_shifts.append(shift)
            bucket_key = "__one_off__" if is_one_off else (wp_id or "__unassigned__")
            if bucket_key not in by_wp:
                lo_d, hi_d = cutoff_period_bounds(
                    target_month, wp["cutoff_day"] if (effective_mode == "cutoff" and wp) else 0
                )
                payday_val = (
                    compute_payday_date(
                        target_month,
                        int(wp.get("payday_month_offset", 1)),
                        int(wp.get("payday_day", 0)),
                        str(wp.get("payday_holiday_shift", "none")),
                    )
                    if wp
                    else None
                )
                by_wp[bucket_key] = {
                    "workplace_id": wp_id or None,
                    "workplace_name": "単発バイト" if is_one_off else (wp["name"] if wp else "勤務先未設定"),
                    "cutoff_day": wp["cutoff_day"] if wp else 0,
                    "period_start": lo_d,
                    "period_end": hi_d,
                    "payday_date": payday_val,
                    "color_key": wp.get("color_key", "primary") if wp else "tertiary" if is_one_off else "neutral",
                    "is_one_off": is_one_off,
                    "transport_mode": wp.get("transport_mode", "daily") if wp else "daily",
                    "transport_capped": False,
                    "shift_count": 0,
                    "paid_minutes": 0,
                    "night_minutes": 0,
                    "overtime_minutes": 0,
                    "wage_yen": 0,
                    "night_bonus_yen": 0,
                    "overtime_bonus_yen": 0,
                    "weekend_bonus_yen": 0,
                    "adjustments_yen": 0,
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
            b["adjustments_yen"] += int(shift.get("adjustments_yen") or 0)
            b["transport_yen"] += max(0, est - wage)
            b["total_yen"] += est
            if is_one_off and shift.get("payday_date"):
                one_off_paydays.add(shift["payday_date"])

        if "__one_off__" in by_wp and len(one_off_paydays) == 1:
            by_wp["__one_off__"]["payday_date"] = next(iter(one_off_paydays))

        # Apply workplace monthly commuter pass or daily transport monthly cap
        for b in by_wp.values():
            wp_id = b.get("workplace_id")
            wp = workplaces.get(wp_id) if wp_id else None
            if wp is None or b["shift_count"] == 0:
                continue
            period_rate = resolve_workplace_rate(wp, b["period_end"])
            t_mode = period_rate.get("transport_mode", "daily")
            b["transport_mode"] = t_mode
            if t_mode == "monthly":
                monthly_fee = int(period_rate.get("transport_yen") or 0)
                if monthly_fee > 0:
                    b["transport_yen"] += monthly_fee
                    b["total_yen"] = b["wage_yen"] + b["transport_yen"]
            else:
                cap = period_rate.get("transport_monthly_cap_yen")
                if cap is not None and cap >= 0 and b["transport_yen"] > cap:
                    b["transport_yen"] = int(cap)
                    b["transport_capped"] = True
                    b["total_yen"] = b["wage_yen"] + b["transport_yen"]

        # Annual rollup (start-date accounting by calendar year YYYY, respecting monthly cap / commuter pass)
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
        # Track per-(month, workplace_key) transport separately for accurate monthly cap / pass aggregation
        annual_wp_month: dict[tuple[str, str], dict] = {}
        ytd_wage = 0
        ytd_worked_shift_transport_only = 0
        planned_wage = 0
        for shift in all_shifts:
            m_key = shift["start"][:7]
            if not m_key.startswith(f"{target_year:04d}-"):
                continue
            is_one_off = bool(shift.get("is_one_off"))
            wp_id = "" if is_one_off else (shift.get("workplace_id") or "")
            est = int(shift.get("estimated_yen") or 0)
            wage = int(shift.get("wage_only_yen", est))
            trans = max(0, est - wage)
            mb = monthly_buckets[m_key]
            mb["shift_count"] += 1
            mb["paid_minutes"] += int(shift.get("paid_minutes") or 0)
            mb["wage_yen"] += wage
            planned_wage += wage

            wp_bucket = "__one_off__" if is_one_off else (wp_id or "__unassigned__")
            awm = annual_wp_month.setdefault(
                (m_key, wp_bucket),
                {"wp_id": wp_id or None, "all_trans": 0, "ytd_trans": 0, "has_worked": False},
            )
            awm["all_trans"] += trans
            if shift["start"][:10] <= today_str:
                ytd_wage += wage
                awm["ytd_trans"] += trans
                awm["has_worked"] = True

        ytd_transport = ytd_worked_shift_transport_only
        planned_transport = 0
        for (m_key, _wp_bucket), awm in annual_wp_month.items():
            wp = workplaces.get(awm["wp_id"]) if awm["wp_id"] else None
            all_t = awm["all_trans"]
            ytd_t = awm["ytd_trans"]
            if wp is not None:
                m_dt = _validate_month(m_key)
                m_last = pycalendar.monthrange(m_dt.year, m_dt.month)[1]
                rate = resolve_workplace_rate(wp, f"{m_key}-{m_last:02d}")
                if rate.get("transport_mode") == "monthly":
                    monthly_fee = int(rate.get("transport_yen") or 0)
                    all_t += monthly_fee
                    if awm["has_worked"]:
                        ytd_t += monthly_fee
                else:
                    cap = rate.get("transport_monthly_cap_yen")
                    if cap is not None and cap >= 0:
                        all_t = min(all_t, int(cap))
                        ytd_t = min(ytd_t, int(cap))
            monthly_buckets[m_key]["transport_yen"] += all_t
            monthly_buckets[m_key]["total_yen"] = monthly_buckets[m_key]["wage_yen"] + monthly_buckets[m_key]["transport_yen"]
            planned_transport += all_t
            ytd_transport += ytd_t

        planned_total = planned_wage + planned_transport
        ytd_total = ytd_wage + ytd_transport

        total_paid = sum(b["paid_minutes"] for b in by_wp.values())
        total_night = sum(b["night_minutes"] for b in by_wp.values())
        total_ot = sum(b["overtime_minutes"] for b in by_wp.values())
        total_wage = sum(b["wage_yen"] for b in by_wp.values())
        total_adjustments = sum(b["adjustments_yen"] for b in by_wp.values())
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
                "adjustments_yen": total_adjustments,
                "transport_yen": total_transport,
                "total_yen": total_yen,
            },
            "workplace_breakdown": sorted(by_wp.values(), key=lambda x: (-x["total_yen"], x["workplace_name"])),
            "workplaces": list(workplaces.values()),
            "calendar_shifts": calendar_shifts,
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
