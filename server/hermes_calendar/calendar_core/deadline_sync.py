"""Idempotent sync of important deadlines and interviews from Career and Today Home into Hermes Calendar."""

from __future__ import annotations

import json
import os
import sqlite3
from datetime import datetime, timedelta, timezone
from pathlib import Path

from calendar_store import CalendarStore

JST = timezone(timedelta(hours=9))
CLOSED_STATUSES = {"done", "completed", "closed", "cancelled", "rejected", "withdrawn", "declined"}


def resolve_career_db(home: Path) -> Path | None:
    env_dir = os.environ.get("CAREER_DATA_DIR", "").strip()
    candidates = []
    if env_dir:
        candidates.append(Path(env_dir).expanduser() / "career.sqlite3")
    candidates.extend(
        [
            home.parent / "career" / "career.sqlite3",
            Path("/var/lib/hermes/career/career.sqlite3"),
        ]
    )
    for path in candidates:
        if path.is_file():
            return path
    return None


def resolve_today_db(home: Path) -> Path | None:
    path = home / "today_home" / "plan.sqlite3"
    return path if path.is_file() else None


def parse_deadline_to_window(raw: str | None, end_raw: str | None = None, is_event: bool = False) -> tuple[str, str] | None:
    """Parse an ISO date or datetime string into local JST (start, end) YYYY-MM-DDTHH:MM."""
    if not isinstance(raw, str) or not raw.strip():
        return None
    text = raw.strip()
    # Date-only: YYYY-MM-DD
    if len(text) == 10:
        try:
            d = datetime.strptime(text, "%Y-%m-%d")
        except ValueError:
            return None
        if is_event:
            return d.strftime("%Y-%m-%dT10:00"), d.strftime("%Y-%m-%dT11:00")
        # Deadlines on a date appear as a crisp 23:00-23:59 slot so they sit cleanly on the due date
        return d.strftime("%Y-%m-%dT23:00"), d.strftime("%Y-%m-%dT23:59")

    try:
        dt = datetime.fromisoformat(text.replace("Z", "+00:00"))
        if dt.tzinfo is not None:
            dt = dt.astimezone(JST).replace(tzinfo=None)
    except ValueError:
        return None

    end_dt: datetime | None = None
    if isinstance(end_raw, str) and end_raw.strip():
        try:
            parsed_end = datetime.fromisoformat(end_raw.strip().replace("Z", "+00:00"))
            if parsed_end.tzinfo is not None:
                parsed_end = parsed_end.astimezone(JST).replace(tzinfo=None)
            if parsed_end > dt:
                end_dt = parsed_end
        except ValueError:
            pass
    if end_dt is None:
        end_dt = dt + timedelta(minutes=60 if is_event else 30)
    return dt.strftime("%Y-%m-%dT%H:%M"), end_dt.strftime("%Y-%m-%dT%H:%M")


def _open_readonly(path: Path) -> sqlite3.Connection:
    conn = sqlite3.connect(f"file:{path.as_posix()}?mode=ro", uri=True, timeout=5)
    conn.row_factory = sqlite3.Row
    return conn


def read_career_items(home: Path) -> tuple[list[dict], list[dict]]:
    """Return (calendar_entries, hub_deadlines) from career.sqlite3 without modifying it."""
    db_path = resolve_career_db(home)
    if db_path is None:
        return [], []
    calendar_entries: list[dict] = []
    hub_deadlines: list[dict] = []
    try:
        conn = _open_readonly(db_path)
    except sqlite3.Error:
        return [], []

    try:
        tables = {r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
        if "entities" not in tables:
            return [], []

        companies: dict[str, str] = {}
        rows = conn.execute("SELECT kind, id, data FROM entities").fetchall()
        parsed_rows: list[tuple[str, str, dict]] = []
        for row in rows:
            try:
                data = json.loads(row["data"])
                if not isinstance(data, dict):
                    continue
            except (TypeError, json.JSONDecodeError):
                continue
            parsed_rows.append((row["kind"], row["id"], data))
            if row["kind"] == "companies":
                name = str(data.get("name") or data.get("title") or "").strip()
                if name:
                    companies[row["id"]] = name

        offer_ids_with_tasks: set[str] = set()
        for kind, ent_id, data in parsed_rows:
            if kind == "tasks" and data.get("deadline_source") == "offer" and isinstance(ent_id, str):
                # offer:<offer_id>:deadline
                parts = ent_id.split(":")
                if len(parts) >= 2 and parts[0] == "offer":
                    offer_ids_with_tasks.add(parts[1])

        for kind, ent_id, data in parsed_rows:
            if kind not in ("tasks", "deadlines", "applications", "offers", "events"):
                continue
            status = str(data.get("status") or "").strip().lower()
            decision = str(data.get("decision") or "").strip().lower()
            if decision == "dismiss":
                continue
            if kind == "offers" and ent_id in offer_ids_with_tasks:
                continue
            if kind == "offers" and data.get("deadline_verification") in ("unconfirmed", "conflict"):
                continue

            completed = bool(data.get("completed")) or status in CLOSED_STATUSES
            company_id = str(data.get("company_id") or "").strip()
            company_name = companies.get(company_id, "")
            raw_title = str(data.get("title") or data.get("name") or "").strip()
            if not raw_title:
                continue
            display_title = f"{company_name} {raw_title}".strip() if (company_name and company_name not in raw_title) else raw_title
            note = str(data.get("note") or data.get("detail") or "").strip() or None
            url = str(data.get("url") or "").strip() or None

            if kind == "events":
                if completed:
                    continue
                win = parse_deadline_to_window(data.get("scheduledAt"), data.get("endAt"), is_event=True)
                if not win:
                    continue
                calendar_entries.append(
                    {
                        "id": f"event:career:{ent_id}",
                        "kind": "event",
                        "title": display_title[:200],
                        "start": win[0],
                        "end": win[1],
                        "source_ref": f"career:events:{ent_id}",
                        "url": url,
                        "note": note,
                        "completed": False,
                    }
                )
                continue

            # Deadlines / tasks / applications / offers
            raw_deadline = data.get("deadline") or data.get("dueAt")
            win = parse_deadline_to_window(raw_deadline, is_event=False)
            if not win:
                continue
            cal_id = f"deadline:career:{kind}:{ent_id}"
            if not completed:
                calendar_entries.append(
                    {
                        "id": cal_id,
                        "kind": "deadline",
                        "title": display_title[:200],
                        "start": win[0],
                        "end": win[1],
                        "source_ref": f"career:{kind}:{ent_id}",
                        "url": url,
                        "note": note,
                        "completed": False,
                    }
                )
            hub_deadlines.append(
                {
                    "id": f"career:{kind}:{ent_id}",
                    "entity_kind": kind,
                    "entity_id": ent_id,
                    "company_id": company_id or None,
                    "company_name": company_name or None,
                    "title": display_title[:200],
                    "deadline": str(raw_deadline).strip(),
                    "done": completed,
                    "url": url,
                    "note": note,
                    "calendar_entry_id": cal_id if not completed else None,
                }
            )
    except sqlite3.Error:
        return [], []
    finally:
        conn.close()

    return calendar_entries, hub_deadlines


ACTIONABLE_KINDS = {"confirmed_obligation", "user_application", "user_goal", "coursework"}


def _decode_state_value(raw: str | None, default):
    if raw is None:
        return default
    try:
        return json.loads(raw)
    except (TypeError, json.JSONDecodeError):
        return raw


def _is_today_deadline_expired(due: str | None, current: datetime) -> bool:
    if not isinstance(due, str) or not due.strip():
        return False
    s = due.strip()
    try:
        parsed = datetime.fromisoformat(s.replace("Z", "+00:00"))
    except ValueError:
        return False
    if "T" not in s:
        return parsed.date() < current.astimezone(JST).date()
    dt = parsed.astimezone(JST) if parsed.tzinfo else parsed.replace(tzinfo=JST)
    return dt < current.astimezone(JST)


def _today_review_reason(task: dict, current: datetime, interested: bool | None) -> str | None:
    if interested is False:
        return "dismissed"
    eligibility = task.get("eligibility") if isinstance(task.get("eligibility"), dict) else None
    expired = _is_today_deadline_expired(task.get("deadline"), current)
    if not eligibility:
        if interested is True:
            return "expired" if expired else None
        if task.get("actionability") == "actionable":
            return None
        return "unclassified"
    kind = eligibility.get("kind")
    if kind not in ACTIONABLE_KINDS and interested is not True:
        return "expired" if expired else "optional" if kind == "optional" else "unknown_relevance"
    if eligibility.get("user_intent") != "confirmed" and interested is not True:
        return "interest_unconfirmed"
    if expired and eligibility.get("deadline_policy") != "remains_actionable":
        return "expired"
    if eligibility.get("action_status") == "unknown" and interested is True:
        return None
    if eligibility.get("action_status") != "pending":
        return "status_unknown" if eligibility.get("action_status") == "unknown" else "closed"
    return None


def read_today_home_state(home: Path, now_jst: datetime | None = None) -> dict:
    """Read today_home/plan.sqlite3 (read-only) to extract actionable tasks, review tasks, and metadata."""
    db_path = resolve_today_db(home)
    empty = {
        "available": False,
        "enabled": False,
        "day": "",
        "plan_day": "",
        "checked_at": "",
        "state": "idle",
        "coverage": [],
        "actionable_tasks": [],
        "review_tasks": [],
        "calendar_entries": [],
    }
    if db_path is None:
        return empty
    try:
        conn = _open_readonly(db_path)
    except sqlite3.Error:
        return empty

    current = now_jst or datetime.now(JST)
    try:
        tables = {r[0] for r in conn.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
        if "state" not in tables or "tasks" not in tables:
            return empty

        state_map: dict[str, str] = {
            r["key"]: r["value"] for r in conn.execute("SELECT key, value FROM state").fetchall()
        }
        settings = _decode_state_value(state_map.get("settings"), {})
        if not isinstance(settings, dict):
            settings = {}
        coverage = _decode_state_value(state_map.get("coverage"), [])
        if not isinstance(coverage, list):
            coverage = []
        day_val = _decode_state_value(state_map.get("day"), "")
        checked_at_val = _decode_state_value(state_map.get("checked_at"), "")
        day_str = str(day_val).strip() if day_val is not None else ""
        checked_at_str = str(checked_at_val).strip() if checked_at_val is not None else ""

        prefs: dict[str, bool] = {}
        if "task_preferences" in tables:
            prefs = {
                r["task_id"]: bool(r["interested"])
                for r in conn.execute("SELECT task_id, interested FROM task_preferences").fetchall()
            }

        req_state = "idle"
        if "requests" in tables:
            last_req = conn.execute("SELECT state FROM requests ORDER BY rowid DESC LIMIT 1").fetchone()
            if last_req:
                req_state = str(last_req["state"] or "idle")

        actionable: list[dict] = []
        review: list[dict] = []
        cal_entries: list[dict] = []

        for row in conn.execute("SELECT id, payload, done FROM tasks").fetchall():
            try:
                task = json.loads(row["payload"])
                if not isinstance(task, dict):
                    continue
            except (TypeError, json.JSONDecodeError):
                continue
            if task.get("resolved"):
                continue
            task_id = str(row["id"])
            done = bool(row["done"])
            interested = prefs.get(task_id)
            reason = _today_review_reason(task, current, interested)
            if reason == "dismissed":
                continue

            is_actionable = reason is None
            record = {
                "id": task_id,
                "title": str(task.get("title") or "").strip(),
                "reason": str(task.get("reason") or "").strip(),
                "source": str(task.get("source") or "gmail"),
                "source_title": str(task.get("source_title") or "").strip(),
                "url": str(task.get("url") or "").strip() or None,
                "priority": int(task.get("priority") or 2),
                "deadline": str(task.get("deadline")).strip() if task.get("deadline") else None,
                "done": done,
                "stale": bool(task.get("stale")),
                "actionable": is_actionable,
                "review_reason": reason,
            }
            if not record["title"]:
                continue

            if is_actionable:
                actionable.append(record)
                win = parse_deadline_to_window(record["deadline"], is_event=False)
                if win:
                    cal_id = f"deadline:today:{task_id}"
                    record["calendar_entry_id"] = cal_id
                    cal_entries.append(
                        {
                            "id": cal_id,
                            "kind": "deadline",
                            "title": record["title"][:200],
                            "start": win[0],
                            "end": win[1],
                            "source_ref": f"today_home:{task_id}",
                            "url": record["url"],
                            "note": record["reason"] or None,
                            "completed": done,
                        }
                    )
            else:
                review.append(record)

        return {
            "available": True,
            "enabled": bool(settings.get("enabled")),
            "day": day_str,
            "plan_day": day_str,
            "checked_at": checked_at_str,
            "state": req_state,
            "coverage": coverage,
            "actionable_tasks": actionable,
            "review_tasks": review,
            "calendar_entries": cal_entries,
        }
    except sqlite3.Error:
        return empty
    finally:
        conn.close()


def sync_deadlines_to_store(
    store: CalendarStore,
    home: Path,
    settings: dict | None = None,
    now_jst: datetime | None = None,
) -> dict:
    """Sync open Career deadlines/interviews and Today Home actionable deadlines into CalendarStore."""
    cfg = settings or store.get_settings()
    career_res = {"source": "career", "upserted": 0, "removed": 0}
    today_res = {"source": "today_home", "upserted": 0, "removed": 0}

    if cfg.get("deadline_sync_career", True):
        career_entries, _ = read_career_items(home)
        career_res = store.reconcile_source_entries("career", career_entries)
    else:
        career_res = store.reconcile_source_entries("career", [])

    if cfg.get("deadline_sync_today", True):
        today_state = read_today_home_state(home, now_jst=now_jst)
        today_res = store.reconcile_source_entries("today_home", today_state["calendar_entries"])
    else:
        today_res = store.reconcile_source_entries("today_home", [])

    return {
        "career": career_res,
        "today_home": today_res,
        "total_synced": career_res["upserted"] + today_res["upserted"],
    }
