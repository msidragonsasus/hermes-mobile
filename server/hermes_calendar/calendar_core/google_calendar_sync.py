"""Google Calendar REST v3 bidirectional adapter reusing existing Hermes OAuth credentials."""

from __future__ import annotations

import json
import os
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path
from typing import Any

JST = timezone(timedelta(hours=9))
GOOGLE_CALENDAR_API = "https://www.googleapis.com/calendar/v3"
GOOGLE_TOKEN_URL = "https://oauth2.googleapis.com/token"
HTTP_TIMEOUT = 6.0
CACHE_TTL_SECONDS = 60.0

_CACHE_LOCK = threading.Lock()
_EVENTS_CACHE: dict[tuple, tuple[float, list[dict], dict]] = {}
_CALENDARS_CACHE: dict[str, tuple[float, list[dict], dict]] = {}


def invalidate_cache() -> None:
    with _CACHE_LOCK:
        _EVENTS_CACHE.clear()
        _CALENDARS_CACHE.clear()


def _http_json(
    url: str,
    method: str = "GET",
    headers: dict[str, str] | None = None,
    payload: dict | None = None,
    form_data: dict[str, str] | None = None,
) -> tuple[int, dict]:
    req_headers = dict(headers or {})
    data: bytes | None = None
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        req_headers.setdefault("Content-Type", "application/json; charset=utf-8")
    elif form_data is not None:
        data = urllib.parse.urlencode(form_data).encode("utf-8")
        req_headers.setdefault("Content-Type", "application/x-www-form-urlencoded")
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, (json.loads(raw) if raw.strip() else {})
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            body = json.loads(raw) if raw.strip() else {}
        except json.JSONDecodeError:
            body = {"error": raw[:200]}
        return err.code, body


def _load_json_safe(path: Path) -> dict | None:
    try:
        if path.is_file():
            data = json.loads(path.read_text(encoding="utf-8"))
            if isinstance(data, dict):
                return data
    except (OSError, json.JSONDecodeError):
        pass
    return None


def _write_json_atomic(path: Path, data: dict) -> None:
    tmp = path.with_suffix(path.suffix + f".tmp.{os.getpid()}")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    try:
        os.chmod(tmp, 0o600)
    except OSError:
        pass
    os.replace(tmp, path)


def _discover_token_source(home: Path) -> dict | None:
    """Locate a Google Calendar OAuth token from Hermes MCP tokens or Workspace credentials."""
    mcp_dir = home / "mcp-tokens"
    mcp_token_path = mcp_dir / "google-calendar.json"
    token_data = _load_json_safe(mcp_token_path)
    if token_data and (token_data.get("access_token") or token_data.get("refresh_token")):
        client_data = _load_json_safe(mcp_dir / "google-calendar.client.json") or {}
        meta_data = _load_json_safe(mcp_dir / "google-calendar.meta.json") or {}
        return {
            "kind": "mcp",
            "token_path": mcp_token_path,
            "data": token_data,
            "client_id": client_data.get("client_id"),
            "client_secret": client_data.get("client_secret"),
            "token_endpoint": meta_data.get("token_endpoint") or GOOGLE_TOKEN_URL,
            "account": "Google カレンダー (MCP)",
        }

    gw_dir = home / "credentials" / "google-workspace-mcp"
    if gw_dir.is_dir():
        for cand in sorted(gw_dir.glob("*.json")):
            if cand.name.startswith(".") or cand.name == "oauth_states.json":
                continue
            gw_data = _load_json_safe(cand)
            if gw_data and (gw_data.get("token") or gw_data.get("refresh_token")):
                return {
                    "kind": "workspace",
                    "token_path": cand,
                    "data": gw_data,
                    "client_id": gw_data.get("client_id"),
                    "client_secret": gw_data.get("client_secret"),
                    "token_endpoint": gw_data.get("token_uri") or GOOGLE_TOKEN_URL,
                    "account": cand.stem,
                }
    return None


def _is_expired(source: dict) -> bool:
    data = source["data"]
    if source["kind"] == "mcp":
        expires_at = data.get("expires_at")
        if isinstance(expires_at, (int, float)):
            return time.time() >= (float(expires_at) - 60)
        return not bool(data.get("access_token"))
    expiry = data.get("expiry")
    if isinstance(expiry, str) and expiry.strip():
        try:
            dt = datetime.fromisoformat(expiry.replace("Z", "+00:00"))
            if dt.tzinfo is None:
                dt = dt.replace(tzinfo=timezone.utc)
            return datetime.now(timezone.utc) >= (dt - timedelta(seconds=60))
        except ValueError:
            pass
    return not bool(data.get("token"))


def _get_access_token(home: Path, http_fn=_http_json) -> tuple[str | None, dict]:
    """Return (access_token, status_dict) without ever logging token secrets."""
    source = _discover_token_source(home)
    if source is None:
        return None, {
            "connected": False,
            "account": None,
            "source_kind": None,
            "error": "Google カレンダーが未接続です",
        }

    data = source["data"]
    access = data.get("access_token") if source["kind"] == "mcp" else data.get("token")
    if access and not _is_expired(source):
        return str(access), {
            "connected": True,
            "account": source["account"],
            "source_kind": source["kind"],
            "error": None,
        }

    refresh_token = data.get("refresh_token")
    client_id = source.get("client_id")
    if not refresh_token or not client_id:
        if access:
            return str(access), {
                "connected": True,
                "account": source["account"],
                "source_kind": source["kind"],
                "error": None,
            }
        return None, {
            "connected": False,
            "account": source["account"],
            "source_kind": source["kind"],
            "error": "Google カレンダーの再認証が必要です",
        }

    form = {
        "grant_type": "refresh_token",
        "refresh_token": str(refresh_token),
        "client_id": str(client_id),
    }
    if source.get("client_secret"):
        form["client_secret"] = str(source["client_secret"])

    try:
        status, body = http_fn(source["token_endpoint"], method="POST", form_data=form)
    except Exception:
        return None, {
            "connected": False,
            "account": source["account"],
            "source_kind": source["kind"],
            "error": "Google 認証の更新に失敗しました",
        }

    new_token = body.get("access_token") if status == 200 and isinstance(body, dict) else None
    if not new_token:
        return None, {
            "connected": False,
            "account": source["account"],
            "source_kind": source["kind"],
            "error": "Google カレンダーの再認証が必要です",
        }

    expires_in = int(body.get("expires_in") or 3600)
    updated = dict(data)
    if source["kind"] == "mcp":
        updated["access_token"] = new_token
        updated["expires_in"] = expires_in
        updated["expires_at"] = time.time() + expires_in
    else:
        updated["token"] = new_token
        updated["expiry"] = (datetime.now(timezone.utc) + timedelta(seconds=expires_in)).isoformat().replace(
            "+00:00", "Z"
        )
    try:
        _write_json_atomic(source["token_path"], updated)
    except OSError:
        pass

    return str(new_token), {
        "connected": True,
        "account": source["account"],
        "source_kind": source["kind"],
        "error": None,
    }


def _parse_gcal_time(item: dict) -> tuple[str, str, bool] | None:
    """Convert Google Calendar event start/end into local JST YYYY-MM-DDTHH:MM strings."""
    start_obj = item.get("start") or {}
    end_obj = item.get("end") or {}
    if start_obj.get("dateTime") and end_obj.get("dateTime"):
        try:
            s_dt = datetime.fromisoformat(str(start_obj["dateTime"]).replace("Z", "+00:00")).astimezone(JST)
            e_dt = datetime.fromisoformat(str(end_obj["dateTime"]).replace("Z", "+00:00")).astimezone(JST)
            if e_dt <= s_dt:
                e_dt = s_dt + timedelta(minutes=30)
            return s_dt.strftime("%Y-%m-%dT%H:%M"), e_dt.strftime("%Y-%m-%dT%H:%M"), False
        except ValueError:
            return None
    if start_obj.get("date"):
        try:
            s_date = datetime.strptime(str(start_obj["date"]), "%Y-%m-%d")
            e_raw = str(end_obj.get("date") or "")
            e_date = datetime.strptime(e_raw, "%Y-%m-%d") if e_raw else (s_date + timedelta(days=1))
            if e_date <= s_date:
                e_date = s_date + timedelta(days=1)
            # Represent all-day event as 00:00 to 23:59 of the last inclusive day so cross-day logic works cleanly
            last_day = e_date - timedelta(days=1)
            return s_date.strftime("%Y-%m-%dT00:00"), last_day.strftime("%Y-%m-%dT23:59"), True
        except ValueError:
            return None
    return None


def list_calendars(home: Path, selected_ids: list[str] | None = None, http_fn=_http_json) -> tuple[list[dict], dict]:
    cache_key = str(home)
    now = time.time()
    with _CACHE_LOCK:
        cached = _CALENDARS_CACHE.get(cache_key)
        if cached and (now - cached[0]) < CACHE_TTL_SECONDS:
            cals, status = cached[1], dict(cached[2])
            sel = set(selected_ids or [])
            return [
                {**c, "selected": (c["id"] in sel) if sel else bool(c.get("primary"))}
                for c in cals
            ], status

    token, status = _get_access_token(home, http_fn=http_fn)
    if not token:
        return [], status

    try:
        code, body = http_fn(
            f"{GOOGLE_CALENDAR_API}/users/me/calendarList?minAccessRole=reader&maxResults=50",
            headers={"Authorization": f"Bearer {token}"},
        )
    except Exception:
        status["error"] = "Google カレンダー一覧を取得できませんでした"
        return [], status

    if code != 200 or not isinstance(body, dict):
        status["error"] = f"Google カレンダー一覧エラー ({code})"
        return [], status

    cals: list[dict] = []
    for item in body.get("items") or []:
        cal_id = str(item.get("id") or "").strip()
        if not cal_id:
            continue
        cals.append(
            {
                "id": cal_id,
                "summary": str(item.get("summaryOverride") or item.get("summary") or cal_id),
                "primary": bool(item.get("primary")),
                "access_role": str(item.get("accessRole") or "reader"),
                "writable": item.get("accessRole") in ("owner", "writer"),
            }
        )
    status["calendars_count"] = len(cals)
    with _CACHE_LOCK:
        _CALENDARS_CACHE[cache_key] = (now, cals, dict(status))

    sel = set(selected_ids or [])
    return [
        {**c, "selected": (c["id"] in sel) if sel else bool(c.get("primary"))}
        for c in cals
    ], status


def fetch_events(
    home: Path,
    lower_jst: str,
    upper_jst: str,
    calendar_ids: list[str] | None = None,
    known_hermes_google_ids: set[str] | None = None,
    known_hermes_entry_ids: set[str] | None = None,
    http_fn=_http_json,
) -> tuple[list[dict], dict]:
    """Fetch Google Calendar events in [lower_jst, upper_jst] and convert to unified CalendarEntry dicts."""
    targets = tuple(calendar_ids) if calendar_ids else ("primary",)
    cache_key = (str(home), lower_jst, upper_jst, targets)
    now = time.time()
    raw_items: list[dict] | None = None
    status: dict | None = None

    with _CACHE_LOCK:
        cached = _EVENTS_CACHE.get(cache_key)
        if cached and (now - cached[0]) < CACHE_TTL_SECONDS:
            raw_items = list(cached[1])
            status = dict(cached[2])

    if raw_items is None:
        token, status = _get_access_token(home, http_fn=http_fn)
        if not token:
            return [], status
        raw_items = []
        time_min = datetime.fromisoformat(lower_jst).replace(tzinfo=JST).isoformat()
        time_max = datetime.fromisoformat(upper_jst).replace(tzinfo=JST).isoformat()
        errors: list[str] = []

        for cal_id in targets:
            encoded_cal = urllib.parse.quote(cal_id, safe="")
            params = urllib.parse.urlencode(
                {
                    "timeMin": time_min,
                    "timeMax": time_max,
                    "singleEvents": "true",
                    "orderBy": "startTime",
                    "maxResults": "250",
                }
            )
            url = f"{GOOGLE_CALENDAR_API}/calendars/{encoded_cal}/events?{params}"
            try:
                code, body = http_fn(url, headers={"Authorization": f"Bearer {token}"})
            except Exception:
                errors.append(f"{cal_id}: 通信エラー")
                continue
            if code != 200 or not isinstance(body, dict):
                errors.append(f"{cal_id}: HTTP {code}")
                continue
            for item in body.get("items") or []:
                if item.get("status") == "cancelled":
                    continue
                parsed = _parse_gcal_time(item)
                if not parsed:
                    continue
                start_s, end_s, is_all_day = parsed
                ev_id = str(item.get("id") or "").strip()
                if not ev_id:
                    continue
                priv = ((item.get("extendedProperties") or {}).get("private") or {})
                hermes_ref = priv.get("hermesEntryId")
                title = str(item.get("summary") or "(無題の予定)").strip() or "(無題の予定)"
                entry: dict[str, Any] = {
                    "id": f"gcal:{cal_id}:{ev_id}",
                    "kind": "event",
                    "title": title,
                    "start": start_s,
                    "end": end_s,
                    "break_minutes": 0,
                    "hourly_yen": None,
                    "source": "google",
                    "source_ref": ev_id,
                    "google_calendar_id": cal_id,
                    "google_event_id": ev_id,
                    "all_day": is_all_day,
                    "readonly": True,
                }
                if item.get("htmlLink"):
                    entry["url"] = str(item["htmlLink"])
                if item.get("description"):
                    entry["note"] = str(item["description"])[:500]
                if hermes_ref:
                    entry["_hermes_entry_id"] = str(hermes_ref)
                raw_items.append(entry)

        if errors:
            status["error"] = " / ".join(errors[:2])
        status["calendars_count"] = len(targets)
        with _CACHE_LOCK:
            _EVENTS_CACHE[cache_key] = (now, list(raw_items), dict(status))

    skip_gids = known_hermes_google_ids or set()
    skip_hids = known_hermes_entry_ids or set()
    filtered: list[dict] = []
    for item in raw_items:
        ev_id = item.get("google_event_id")
        href = item.get("_hermes_entry_id")
        if (ev_id and ev_id in skip_gids) or (href and href in skip_hids):
            continue
        clean = {k: v for k, v in item.items() if not k.startswith("_")}
        filtered.append(clean)
    return filtered, status or {"connected": False}


def push_entry(home: Path, entry: dict, calendar_id: str = "primary", http_fn=_http_json) -> dict:
    """Idempotently create or update a Hermes entry inside Google Calendar."""
    token, status = _get_access_token(home, http_fn=http_fn)
    if not token:
        raise RuntimeError(status.get("error") or "Google カレンダーに接続できません")

    target_cal = entry.get("google_calendar_id") or calendar_id or "primary"
    encoded_cal = urllib.parse.quote(target_cal, safe="")
    start_iso = datetime.fromisoformat(entry["start"]).replace(tzinfo=JST).isoformat()
    end_iso = datetime.fromisoformat(entry["end"]).replace(tzinfo=JST).isoformat()

    kind_prefix = {"shift": "[シフト] ", "deadline": "[締切] "}.get(entry.get("kind", "event"), "")
    summary = entry["title"]
    if kind_prefix and not summary.startswith(kind_prefix.strip()):
        summary = f"{kind_prefix}{summary}"

    desc_lines = []
    if entry.get("note"):
        desc_lines.append(str(entry["note"]))
    if entry.get("kind") == "shift" and entry.get("estimated_yen") is not None:
        desc_lines.append(f"見込み給与: ¥{int(entry['estimated_yen']):,}")
    if entry.get("url"):
        desc_lines.append(str(entry["url"]))
    desc_lines.append(f"Hermes ID: {entry['id']}")

    payload = {
        "summary": summary,
        "description": "\n".join(desc_lines),
        "start": {"dateTime": start_iso, "timeZone": "Asia/Tokyo"},
        "end": {"dateTime": end_iso, "timeZone": "Asia/Tokyo"},
        "extendedProperties": {"private": {"hermesEntryId": str(entry["id"])}},
    }

    existing_event_id = entry.get("google_event_id")
    headers = {"Authorization": f"Bearer {token}"}
    if existing_event_id:
        encoded_ev = urllib.parse.quote(str(existing_event_id), safe="")
        code, body = http_fn(
            f"{GOOGLE_CALENDAR_API}/calendars/{encoded_cal}/events/{encoded_ev}",
            method="PATCH",
            headers=headers,
            payload=payload,
        )
        if code == 404:
            existing_event_id = None
        elif code not in (200, 201):
            raise RuntimeError(f"Google カレンダー更新エラー (HTTP {code})")

    if not existing_event_id:
        code, body = http_fn(
            f"{GOOGLE_CALENDAR_API}/calendars/{encoded_cal}/events",
            method="POST",
            headers=headers,
            payload=payload,
        )
        if code not in (200, 201):
            raise RuntimeError(f"Google カレンダー登録エラー (HTTP {code})")

    invalidate_cache()
    return {
        "google_calendar_id": target_cal,
        "google_event_id": str(body.get("id") or existing_event_id or ""),
        "html_link": body.get("htmlLink"),
    }


def delete_pushed_event(home: Path, calendar_id: str, event_id: str, http_fn=_http_json) -> bool:
    if not calendar_id or not event_id:
        return False
    token, _ = _get_access_token(home, http_fn=http_fn)
    if not token:
        return False
    encoded_cal = urllib.parse.quote(calendar_id, safe="")
    encoded_ev = urllib.parse.quote(event_id, safe="")
    try:
        code, _ = http_fn(
            f"{GOOGLE_CALENDAR_API}/calendars/{encoded_cal}/events/{encoded_ev}",
            method="DELETE",
            headers={"Authorization": f"Bearer {token}"},
        )
        invalidate_cache()
        return code in (200, 204, 404, 410)
    except Exception:
        return False
