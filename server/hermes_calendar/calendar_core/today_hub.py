"""Unified, deduplicated Today Hub payload combining Calendar, Google Calendar, Career, Today Home, and Manual Todos."""

from __future__ import annotations

import re
from datetime import datetime, timedelta, timezone
from pathlib import Path

from calendar_store import CalendarStore, current_jst_date
from calendar_core.deadline_sync import read_career_items, read_today_home_state, sync_deadlines_to_store
from calendar_core.google_calendar_sync import fetch_events as fetch_google_events

JST = timezone(timedelta(hours=9))
WHITESPACE_RE = re.compile(r"[\s　・\-_/()（）【】\[\]]+")


def _norm_key(text: str) -> str:
    return WHITESPACE_RE.sub("", text.lower())[:48]


def _deadline_day(raw: str | None) -> str | None:
    if not isinstance(raw, str) or not raw.strip():
        return None
    s = raw.strip()
    return s[:10] if len(s) >= 10 else None


def _is_overdue(raw: str | None, now_jst: datetime) -> bool:
    if not isinstance(raw, str) or not raw.strip():
        return False
    s = raw.strip()
    today_str = now_jst.strftime("%Y-%m-%d")
    if len(s) == 10:
        return s < today_str
    try:
        dt = datetime.fromisoformat(s.replace("Z", "+00:00"))
        if dt.tzinfo is not None:
            dt = dt.astimezone(JST)
        else:
            dt = dt.replace(tzinfo=JST)
        return dt < now_jst
    except ValueError:
        return False


def build_today_hub(
    store: CalendarStore,
    home: Path,
    include_google: bool = True,
    now_jst: datetime | None = None,
    google_fetcher=fetch_google_events,
) -> dict:
    now = now_jst or datetime.now(JST)
    today_str = now.strftime("%Y-%m-%d")
    horizon_str = (now.date() + timedelta(days=7)).isoformat()
    settings = store.get_settings()

    # Ensure deadlines are freshly reflected in calendar
    sync_deadlines_to_store(store, home, settings, now_jst=now)

    day_lower = f"{today_str}T00:00"
    day_upper = f"{today_str}T23:59"
    local_today = store.list_range(day_lower, day_upper)

    google_status: dict = {"connected": False, "error": None, "calendars_count": 0}
    google_today: list[dict] = []
    if include_google and settings.get("google_sync_enabled", True):
        known_gids = {e["google_event_id"] for e in local_today if e.get("google_event_id")}
        known_hids = {e["id"] for e in local_today}
        google_today, google_status = google_fetcher(
            home,
            day_lower,
            day_upper,
            calendar_ids=settings.get("google_selected_calendars") or None,
            known_hermes_google_ids=known_gids,
            known_hermes_entry_ids=known_hids,
        )

    # 1. Today's chronological schedule (shifts + timed events + Google Calendar + Career interviews)
    schedule: list[dict] = []
    for entry in sorted(local_today + google_today, key=lambda e: (e["start"], e["id"])):
        if entry["kind"] == "deadline" and entry.get("completed"):
            continue
        schedule.append(entry)

    # 2. Gather tasks across manual_todos, today_home, and career (with deduplication!)
    manual_todos = store.list_todos()
    today_state = read_today_home_state(home, now_jst=now)
    _, career_deadlines = read_career_items(home)

    active_tasks: list[dict] = []
    overdue_tasks: list[dict] = []
    done_tasks: list[dict] = []
    seen_fingerprints: set[tuple[str, str]] = set()

    def register(task: dict) -> None:
        fp = (_norm_key(task["title"]), _deadline_day(task.get("deadline")) or "")
        if fp[0] and fp in seen_fingerprints:
            return
        if fp[0]:
            seen_fingerprints.add(fp)
        if task["done"]:
            done_tasks.append(task)
        elif task["overdue"]:
            overdue_tasks.append(task)
        else:
            active_tasks.append(task)

    # 2a. Manual todos first (highest user ownership)
    for todo in manual_todos:
        due = todo.get("due_date")
        cal_id = f"deadline:todo:{todo['id']}" if (todo.get("add_to_calendar") and due) else None
        register(
            {
                "id": f"manual:{todo['id']}",
                "raw_id": todo["id"],
                "title": todo["title"],
                "source": "manual",
                "source_label": "自分で追加",
                "deadline": due,
                "priority": int(todo.get("priority") or 2),
                "done": bool(todo["done"]),
                "overdue": (not todo["done"]) and _is_overdue(due, now),
                "in_calendar": cal_id is not None,
                "calendar_entry_id": cal_id,
                "url": None,
                "note": todo.get("note") or None,
                "can_toggle_done": True,
                "can_delete": True,
            }
        )

    # 2b. Career deadlines due within 7 days OR overdue (fixes silent overdue drop!)
    for item in career_deadlines:
        due = item.get("deadline")
        due_day = _deadline_day(due)
        overdue = (not item["done"]) and _is_overdue(due, now)
        if item["done"]:
            continue
        if not overdue and due_day and due_day > horizon_str:
            continue
        priority = 1 if (overdue or due_day == today_str) else 2
        register(
            {
                "id": item["id"],
                "raw_id": item["entity_id"],
                "title": item["title"],
                "source": "career",
                "source_label": "就活",
                "deadline": due,
                "priority": priority,
                "done": False,
                "overdue": overdue,
                "in_calendar": item.get("calendar_entry_id") is not None,
                "calendar_entry_id": item.get("calendar_entry_id"),
                "url": item.get("url"),
                "note": item.get("note"),
                "company_name": item.get("company_name"),
                "can_toggle_done": False,
                "can_delete": False,
            }
        )

    # 2c. Today Home actionable tasks (manaba + Gmail)
    for item in today_state["actionable_tasks"]:
        due = item.get("deadline")
        overdue = (not item["done"]) and _is_overdue(due, now)
        src = item.get("source") or "gmail"
        register(
            {
                "id": f"today:{item['id']}",
                "raw_id": item["id"],
                "title": item["title"],
                "source": src,
                "source_label": "manaba" if src == "manaba" else "メール",
                "deadline": due,
                "priority": int(item.get("priority") or 2),
                "done": bool(item["done"]),
                "overdue": overdue,
                "in_calendar": item.get("calendar_entry_id") is not None,
                "calendar_entry_id": item.get("calendar_entry_id"),
                "url": item.get("url"),
                "note": item.get("reason") or None,
                "can_toggle_done": True,
                "can_delete": False,
            }
        )

    active_tasks.sort(key=lambda t: (t["priority"], _deadline_day(t.get("deadline")) or "9999-12-31", t["id"]))
    overdue_tasks.sort(key=lambda t: (_deadline_day(t.get("deadline")) or "", t["id"]), reverse=True)

    return {
        "today": today_str,
        "schedule": schedule,
        "tasks": active_tasks,
        "overdue": overdue_tasks,
        "done": done_tasks,
        "review_count": len(today_state["review_tasks"]),
        "today_plan_meta": {
            "available": today_state["available"],
            "enabled": today_state["enabled"],
            "plan_day": today_state["plan_day"],
            "checked_at": today_state["checked_at"],
            "state": today_state["state"],
            "fresh": today_state["plan_day"] == today_str,
            "coverage": today_state["coverage"],
        },
        "google_status": google_status,
    }
