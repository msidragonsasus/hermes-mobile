from __future__ import annotations

import calendar as pycalendar
import os
import re
import sqlite3
from pathlib import Path
from typing import Literal
from urllib.parse import urlsplit

from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, ConfigDict, StrictBool, StrictFloat, StrictInt

from calendar_store import (
    CalendarError,
    CalendarStore,
    current_jst_month,
    summarize_month,
)
from calendar_core.deadline_sync import sync_deadlines_to_store
from calendar_core.google_calendar_sync import (
    delete_pushed_event,
    fetch_events as fetch_google_events,
    invalidate_cache as invalidate_google_cache,
    list_calendars as list_google_calendars,
    push_entry as push_google_entry,
)
from calendar_core.today_hub import build_today_hub

try:
    from hermes_cli.plugin_host_http_auth import admitted_for_sensitive_route
except ImportError:
    admitted_for_sensitive_route = None


def resolve_home(profile: str | None):
    from hermes_cli.profiles import get_profile_dir, profile_exists
    from hermes_constants import get_hermes_home, profile_name_for_home

    if os.environ.get("HERMES_PLUGIN_HOST_PROCESS") == "1":
        home = get_hermes_home()
        actual = profile_name_for_home(home)
        if profile and profile != actual:
            raise CalendarError("profile_mismatch", "プロファイルが一致しません", 403)
        return home, actual
    profile = profile or "default"
    if not re.fullmatch(r"[a-zA-Z0-9_-]{1,80}", profile) or not profile_exists(profile):
        raise CalendarError("profile_missing", "指定されたプロファイルが見つかりません", 404)
    return get_profile_dir(profile), profile


def require_session(request: Request):
    if admitted_for_sensitive_route is None:
        raise HTTPException(503, detail={"code": "standard_auth_unavailable"})
    if not admitted_for_sensitive_route(request):
        raise HTTPException(401, detail={"code": "dashboard_session_required"})
    origin = request.headers.get("origin")
    if request.method != "GET" and origin and urlsplit(origin).netloc != request.url.netloc:
        raise HTTPException(403, detail={"code": "cross_origin_write"})


class EntryCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")
    id: str | None = None
    kind: Literal["shift", "event", "deadline"]
    title: str = ""
    start: str
    end: str
    break_minutes: StrictInt = 0
    hourly_yen: StrictInt | None = None
    workplace_id: str | None = None
    transport_yen: StrictInt | None = None
    night_multiplier: StrictFloat | StrictInt | None = None
    overtime_multiplier: StrictFloat | StrictInt | None = None
    weekend_bonus_yen: StrictInt | None = None
    url: str | None = None
    note: str | None = None
    completed: StrictBool = False
    push_to_google: StrictBool | None = None
    is_one_off: StrictBool = False
    pay_type: str | None = None
    daily_yen: StrictInt | None = None
    payday_date: str | None = None
    color_key: str | None = None
    night_bonus_mode: str | None = None
    night_bonus_yen: StrictInt | None = None
    night_start_minute: StrictInt | None = None
    night_end_minute: StrictInt | None = None
    overtime_bonus_mode: str | None = None
    overtime_bonus_yen: StrictInt | None = None
    overtime_threshold_minutes: StrictInt | None = None
    adjustments: list[dict] | None = None


class EntryUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["shift", "event", "deadline"]
    title: str = ""
    start: str
    end: str
    break_minutes: StrictInt = 0
    hourly_yen: StrictInt | None = None
    workplace_id: str | None = None
    transport_yen: StrictInt | None = None
    night_multiplier: StrictFloat | StrictInt | None = None
    overtime_multiplier: StrictFloat | StrictInt | None = None
    weekend_bonus_yen: StrictInt | None = None
    url: str | None = None
    note: str | None = None
    completed: StrictBool | None = None
    push_to_google: StrictBool | None = None
    is_one_off: StrictBool = False
    pay_type: str | None = None
    daily_yen: StrictInt | None = None
    payday_date: str | None = None
    color_key: str | None = None
    night_bonus_mode: str | None = None
    night_bonus_yen: StrictInt | None = None
    night_start_minute: StrictInt | None = None
    night_end_minute: StrictInt | None = None
    overtime_bonus_mode: str | None = None
    overtime_bonus_yen: StrictInt | None = None
    overtime_threshold_minutes: StrictInt | None = None
    adjustments: list[dict] | None = None


class WorkplaceUpsert(BaseModel):
    model_config = ConfigDict(extra="forbid")
    id: str | None = None
    name: str
    hourly_yen: StrictInt = 0
    night_multiplier: StrictFloat | StrictInt = 1.25
    overtime_multiplier: StrictFloat | StrictInt = 1.25
    overtime_threshold_minutes: StrictInt = 480
    weekend_bonus_yen: StrictInt = 0
    transport_yen: StrictInt = 0
    default_break_minutes: StrictInt = 0
    cutoff_day: StrictInt = 0
    color_key: str = "primary"
    archived: StrictBool = False
    wage_rates: list[dict] | None = None
    break_rules: list[dict] | None = None
    pay_type: str = "hourly"
    daily_yen: StrictInt | None = None
    transport_mode: str = "daily"
    transport_monthly_cap_yen: StrictInt | None = None
    payday_month_offset: StrictInt = 1
    payday_day: StrictInt = 0
    payday_holiday_shift: str = "none"
    holiday_days: list[int] | None = None
    holiday_include_jp_holidays: StrictBool = False
    night_start_minute: StrictInt = 1320
    night_end_minute: StrictInt = 300
    night_bonus_mode: str = "percent"
    night_bonus_yen: StrictInt = 0
    holiday_night_enabled: StrictBool = False
    holiday_night_bonus_mode: str = "percent"
    holiday_night_multiplier: StrictFloat | StrictInt | None = None
    holiday_night_bonus_yen: StrictInt | None = None
    overtime_bonus_mode: str = "percent"
    overtime_bonus_yen: StrictInt = 0


class SettingsPatch(BaseModel):
    model_config = ConfigDict(extra="forbid")
    google_sync_enabled: StrictBool | None = None
    google_selected_calendars: list[str] | None = None
    google_write_calendar_id: str | None = None
    google_auto_push_shifts: StrictBool | None = None
    google_auto_push_deadlines: StrictBool | None = None
    deadline_sync_career: StrictBool | None = None
    deadline_sync_today: StrictBool | None = None
    annual_income_cap_yen: StrictInt | None = None


class TodoCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")
    id: str | None = None
    title: str
    due_date: str | None = None
    priority: StrictInt = 2
    note: str = ""
    add_to_calendar: StrictBool = False


class TodoPatch(BaseModel):
    model_config = ConfigDict(extra="forbid")
    done: StrictBool | None = None
    title: str | None = None
    due_date: str | None = None
    priority: StrictInt | None = None
    note: str | None = None
    add_to_calendar: StrictBool | None = None


class PushGoogleRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    calendar_id: str | None = None


def _month_bounds(month_value: str) -> tuple[str, str]:
    year_s, mon_s = month_value.split("-")
    year, mon = int(year_s), int(mon_s)
    last = pycalendar.monthrange(year, mon)[1]
    return f"{year:04d}-{mon:02d}-01T00:00", f"{year:04d}-{mon:02d}-{last:02d}T23:59"


def create_router(
    resolver=resolve_home,
    google_events_fn=fetch_google_events,
    google_calendars_fn=list_google_calendars,
    google_push_fn=push_google_entry,
    google_delete_fn=delete_pushed_event,
):
    router = APIRouter(dependencies=[Depends(require_session)])

    def invoke(profile: str | None, action):
        try:
            home, name = resolver(profile)
            return action(CalendarStore(home=home), Path(home), name)
        except CalendarError as error:
            raise HTTPException(error.status, detail={"code": error.code, "message": error.message}) from None
        except (sqlite3.Error, OSError):
            raise HTTPException(503, detail={"code": "storage_unavailable"}) from None

    def _maybe_push(store: CalendarStore, home: Path, entry: dict, explicit: bool | None) -> tuple[dict, str | None]:
        settings = store.get_settings()
        should_push = explicit
        if should_push is None:
            if entry.get("google_event_id"):
                should_push = True
            elif entry["kind"] == "shift" and settings.get("google_auto_push_shifts"):
                should_push = True
            elif entry["kind"] == "deadline" and settings.get("google_auto_push_deadlines"):
                should_push = True
            else:
                should_push = False
        if not should_push:
            return entry, None
        target_cal = entry.get("google_calendar_id") or settings.get("google_write_calendar_id") or "primary"
        try:
            pushed = google_push_fn(home, entry, calendar_id=target_cal)
            updated = store.set_google_link(entry["id"], pushed["google_calendar_id"], pushed["google_event_id"])
            return (updated or entry), None
        except Exception as err:
            return entry, str(err)

    @router.get("/month")
    def month_entries(
        month: str | None = None,
        include_google: bool = True,
        sync_deadlines: bool = True,
        profile: str | None = None,
    ):
        def _action(store: CalendarStore, home: Path, _name: str):
            target = month or current_jst_month()
            settings = store.get_settings()
            deadline_sync_result = None
            if sync_deadlines:
                deadline_sync_result = sync_deadlines_to_store(store, home, settings)

            local_entries = store.list_month(target)
            google_status = {"connected": False, "error": None, "calendars_count": 0}
            google_entries: list[dict] = []
            if include_google and settings.get("google_sync_enabled", True):
                lower, upper = _month_bounds(target)
                known_gids = {e["google_event_id"] for e in local_entries if e.get("google_event_id")}
                known_hids = {e["id"] for e in local_entries}
                google_entries, google_status = google_events_fn(
                    home,
                    lower,
                    upper,
                    calendar_ids=settings.get("google_selected_calendars") or None,
                    known_hermes_google_ids=known_gids,
                    known_hermes_entry_ids=known_hids,
                )

            merged = sorted(local_entries + google_entries, key=lambda e: (e["start"], e["id"]))
            return {
                "month": target,
                "entries": merged,
                "summary": summarize_month(target, merged),
                "google_status": google_status,
                "synced_deadlines": deadline_sync_result["total_synced"] if deadline_sync_result else 0,
            }

        return invoke(profile, _action)

    @router.post("/entries")
    def add_entry(body: EntryCreate, profile: str | None = None):
        def _action(store: CalendarStore, home: Path, _name: str):
            entry = store.add(
                entry_id=body.id,
                kind=body.kind,
                title=body.title,
                start=body.start,
                end=body.end,
                break_minutes=body.break_minutes,
                hourly_yen=body.hourly_yen,
                workplace_id=body.workplace_id,
                transport_yen=body.transport_yen,
                night_multiplier=float(body.night_multiplier) if body.night_multiplier is not None else None,
                overtime_multiplier=float(body.overtime_multiplier) if body.overtime_multiplier is not None else None,
                weekend_bonus_yen=body.weekend_bonus_yen,
                url=body.url,
                note=body.note,
                completed=body.completed,
                is_one_off=body.is_one_off,
                pay_type=body.pay_type,
                daily_yen=body.daily_yen,
                payday_date=body.payday_date,
                color_key=body.color_key,
                night_bonus_mode=body.night_bonus_mode,
                night_bonus_yen=body.night_bonus_yen,
                night_start_minute=body.night_start_minute,
                night_end_minute=body.night_end_minute,
                overtime_bonus_mode=body.overtime_bonus_mode,
                overtime_bonus_yen=body.overtime_bonus_yen,
                overtime_threshold_minutes=body.overtime_threshold_minutes,
                adjustments=body.adjustments,
            )
            entry, push_err = _maybe_push(store, home, entry, body.push_to_google)
            resp: dict = {"entry": entry}
            if push_err:
                resp["google_push_error"] = push_err
            return resp

        return invoke(profile, _action)

    @router.put("/entries/{entry_id}")
    def edit_entry(entry_id: str, body: EntryUpdate, profile: str | None = None):
        def _action(store: CalendarStore, home: Path, _name: str):
            entry = store.edit(
                entry_id=entry_id,
                kind=body.kind,
                title=body.title,
                start=body.start,
                end=body.end,
                break_minutes=body.break_minutes,
                hourly_yen=body.hourly_yen,
                workplace_id=body.workplace_id,
                transport_yen=body.transport_yen,
                night_multiplier=float(body.night_multiplier) if body.night_multiplier is not None else None,
                overtime_multiplier=float(body.overtime_multiplier) if body.overtime_multiplier is not None else None,
                weekend_bonus_yen=body.weekend_bonus_yen,
                url=body.url,
                note=body.note,
                completed=body.completed,
                is_one_off=body.is_one_off,
                pay_type=body.pay_type,
                daily_yen=body.daily_yen,
                payday_date=body.payday_date,
                color_key=body.color_key,
                night_bonus_mode=body.night_bonus_mode,
                night_bonus_yen=body.night_bonus_yen,
                night_start_minute=body.night_start_minute,
                night_end_minute=body.night_end_minute,
                overtime_bonus_mode=body.overtime_bonus_mode,
                overtime_bonus_yen=body.overtime_bonus_yen,
                overtime_threshold_minutes=body.overtime_threshold_minutes,
                adjustments=body.adjustments,
            )
            entry, push_err = _maybe_push(store, home, entry, body.push_to_google)
            resp: dict = {"entry": entry}
            if push_err:
                resp["google_push_error"] = push_err
            return resp

        return invoke(profile, _action)

    @router.delete("/entries/{entry_id}")
    def delete_entry(entry_id: str, profile: str | None = None):
        def _action(store: CalendarStore, home: Path, _name: str):
            result = store.delete(entry_id)
            if result.get("deleted") and result.get("google_event_id"):
                google_delete_fn(
                    home,
                    result.get("google_calendar_id") or "primary",
                    result["google_event_id"],
                )
            return {"id": result["id"], "deleted": result["deleted"]}

        return invoke(profile, _action)

    @router.post("/entries/{entry_id}/push-google")
    def push_entry_to_google(entry_id: str, body: PushGoogleRequest | None = None, profile: str | None = None):
        def _action(store: CalendarStore, home: Path, _name: str):
            entry = store.get_entry(entry_id)
            if not entry:
                raise CalendarError("entry_not_found", "指定された予定がありません", 404)
            settings = store.get_settings()
            cal_id = (body.calendar_id if body and body.calendar_id else None) or settings.get(
                "google_write_calendar_id", "primary"
            )
            try:
                pushed = google_push_fn(home, entry, calendar_id=cal_id)
            except Exception as err:
                raise CalendarError("google_push_failed", str(err), 502) from None
            updated = store.set_google_link(entry["id"], pushed["google_calendar_id"], pushed["google_event_id"])
            return {"entry": updated or entry, "google": pushed}

        return invoke(profile, _action)

    # --- Workplaces & Payroll ---
    @router.get("/workplaces")
    def list_workplaces(include_archived: bool = False, profile: str | None = None):
        return invoke(
            profile,
            lambda store, _home, _name: {"workplaces": store.list_workplaces(include_archived=include_archived)},
        )

    @router.post("/workplaces")
    def create_workplace(body: WorkplaceUpsert, profile: str | None = None):
        return invoke(
            profile,
            lambda store, _home, _name: {
                "workplace": store.save_workplace(
                    workplace_id=body.id,
                    name=body.name,
                    hourly_yen=body.hourly_yen,
                    night_multiplier=float(body.night_multiplier),
                    overtime_multiplier=float(body.overtime_multiplier),
                    overtime_threshold_minutes=body.overtime_threshold_minutes,
                    weekend_bonus_yen=body.weekend_bonus_yen,
                    transport_yen=body.transport_yen,
                    default_break_minutes=body.default_break_minutes,
                    cutoff_day=body.cutoff_day,
                    color_key=body.color_key,
                    archived=body.archived,
                    wage_rates=body.wage_rates,
                    break_rules=body.break_rules,
                    pay_type=body.pay_type,
                    daily_yen=body.daily_yen,
                    transport_mode=body.transport_mode,
                    transport_monthly_cap_yen=body.transport_monthly_cap_yen,
                    payday_month_offset=body.payday_month_offset,
                    payday_day=body.payday_day,
                    payday_holiday_shift=body.payday_holiday_shift,
                    holiday_days=body.holiday_days,
                    holiday_include_jp_holidays=body.holiday_include_jp_holidays,
                    night_start_minute=body.night_start_minute,
                    night_end_minute=body.night_end_minute,
                    night_bonus_mode=body.night_bonus_mode,
                    night_bonus_yen=body.night_bonus_yen,
                    holiday_night_enabled=body.holiday_night_enabled,
                    holiday_night_bonus_mode=body.holiday_night_bonus_mode,
                    holiday_night_multiplier=(
                        float(body.holiday_night_multiplier) if body.holiday_night_multiplier is not None else None
                    ),
                    holiday_night_bonus_yen=body.holiday_night_bonus_yen,
                    overtime_bonus_mode=body.overtime_bonus_mode,
                    overtime_bonus_yen=body.overtime_bonus_yen,
                )
            },
        )

    @router.put("/workplaces/{workplace_id}")
    def update_workplace(workplace_id: str, body: WorkplaceUpsert, profile: str | None = None):
        return invoke(
            profile,
            lambda store, _home, _name: {
                "workplace": store.save_workplace(
                    workplace_id=workplace_id,
                    name=body.name,
                    hourly_yen=body.hourly_yen,
                    night_multiplier=float(body.night_multiplier),
                    overtime_multiplier=float(body.overtime_multiplier),
                    overtime_threshold_minutes=body.overtime_threshold_minutes,
                    weekend_bonus_yen=body.weekend_bonus_yen,
                    transport_yen=body.transport_yen,
                    default_break_minutes=body.default_break_minutes,
                    cutoff_day=body.cutoff_day,
                    color_key=body.color_key,
                    archived=body.archived,
                    wage_rates=body.wage_rates,
                    break_rules=body.break_rules,
                    pay_type=body.pay_type,
                    daily_yen=body.daily_yen,
                    transport_mode=body.transport_mode,
                    transport_monthly_cap_yen=body.transport_monthly_cap_yen,
                    payday_month_offset=body.payday_month_offset,
                    payday_day=body.payday_day,
                    payday_holiday_shift=body.payday_holiday_shift,
                    holiday_days=body.holiday_days,
                    holiday_include_jp_holidays=body.holiday_include_jp_holidays,
                    night_start_minute=body.night_start_minute,
                    night_end_minute=body.night_end_minute,
                    night_bonus_mode=body.night_bonus_mode,
                    night_bonus_yen=body.night_bonus_yen,
                    holiday_night_enabled=body.holiday_night_enabled,
                    holiday_night_bonus_mode=body.holiday_night_bonus_mode,
                    holiday_night_multiplier=(
                        float(body.holiday_night_multiplier) if body.holiday_night_multiplier is not None else None
                    ),
                    holiday_night_bonus_yen=body.holiday_night_bonus_yen,
                    overtime_bonus_mode=body.overtime_bonus_mode,
                    overtime_bonus_yen=body.overtime_bonus_yen,
                )
            },
        )

    @router.delete("/workplaces/{workplace_id}")
    def remove_workplace(workplace_id: str, profile: str | None = None):
        return invoke(profile, lambda store, _home, _name: store.delete_workplace(workplace_id))

    @router.get("/payroll")
    def payroll(
        month: str | None = None,
        year: str | None = None,
        mode: str = "calendar",
        profile: str | None = None,
    ):
        return invoke(profile, lambda store, _home, _name: store.payroll_payload(month, year, mode))

    # --- Settings & Google Calendar Sync ---
    @router.get("/settings")
    def get_settings(profile: str | None = None):
        return invoke(profile, lambda store, _home, _name: {"settings": store.get_settings()})

    @router.put("/settings")
    def update_settings(body: SettingsPatch, profile: str | None = None):
        def _action(store: CalendarStore, _home: Path, _name: str):
            updated = store.update_settings(body.model_dump(exclude_none=True))
            invalidate_google_cache()
            return {"settings": updated}

        return invoke(profile, _action)

    @router.get("/google/calendars")
    def google_calendars(profile: str | None = None):
        def _action(store: CalendarStore, home: Path, _name: str):
            settings = store.get_settings()
            cals, status = google_calendars_fn(home, selected_ids=settings.get("google_selected_calendars"))
            return {"calendars": cals, "status": status, "settings": settings}

        return invoke(profile, _action)

    @router.post("/sync")
    def trigger_sync(month: str | None = None, push_deadlines: bool = False, profile: str | None = None):
        def _action(store: CalendarStore, home: Path, _name: str):
            invalidate_google_cache()
            settings = store.get_settings()
            dl_res = sync_deadlines_to_store(store, home, settings)
            pushed_count = 0
            push_errors: list[str] = []
            if push_deadlines or settings.get("google_auto_push_deadlines"):
                target_month = month or current_jst_month()
                target_cal = settings.get("google_write_calendar_id") or "primary"
                for entry in store.list_month(target_month):
                    if entry["kind"] == "deadline" and not entry.get("completed") and not entry.get("google_event_id"):
                        try:
                            pushed = google_push_fn(home, entry, calendar_id=target_cal)
                            store.set_google_link(entry["id"], pushed["google_calendar_id"], pushed["google_event_id"])
                            pushed_count += 1
                        except Exception as err:
                            push_errors.append(str(err))
                            break
            return {
                "deadlines": dl_res,
                "pushed_to_google": pushed_count,
                "push_errors": push_errors,
            }

        return invoke(profile, _action)

    # --- Refreshed Today Hub & Manual Todos ---
    @router.get("/today-hub")
    def today_hub(include_google: bool = True, profile: str | None = None):
        return invoke(
            profile,
            lambda store, home, _name: build_today_hub(
                store, home, include_google=include_google, google_fetcher=google_events_fn
            ),
        )

    @router.get("/todos")
    def list_todos(profile: str | None = None):
        return invoke(profile, lambda store, _home, _name: {"todos": store.list_todos()})

    @router.post("/todos")
    def add_todo(body: TodoCreate, profile: str | None = None):
        return invoke(
            profile,
            lambda store, _home, _name: {
                "todo": store.add_todo(
                    title=body.title,
                    due_date=body.due_date,
                    priority=body.priority,
                    note=body.note,
                    add_to_calendar=body.add_to_calendar,
                    todo_id=body.id,
                )
            },
        )

    @router.patch("/todos/{todo_id}")
    def update_todo(todo_id: str, body: TodoPatch, profile: str | None = None):
        return invoke(
            profile,
            lambda store, _home, _name: {
                "todo": store.update_todo(
                    todo_id=todo_id,
                    done=body.done,
                    title=body.title,
                    due_date=body.due_date,
                    priority=body.priority,
                    note=body.note,
                    add_to_calendar=body.add_to_calendar,
                )
            },
        )

    @router.delete("/todos/{todo_id}")
    def delete_todo(todo_id: str, profile: str | None = None):
        return invoke(profile, lambda store, _home, _name: store.delete_todo(todo_id))

    return router
