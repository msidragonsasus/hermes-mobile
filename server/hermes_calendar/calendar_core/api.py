from __future__ import annotations

import os
import re
import sqlite3
from typing import Literal
from urllib.parse import urlsplit

from fastapi import APIRouter, Depends, HTTPException, Request
from pydantic import BaseModel, ConfigDict, StrictInt

from calendar_store import CalendarError, CalendarStore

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
    kind: Literal["shift", "event"]
    title: str
    start: str
    end: str
    break_minutes: StrictInt = 0
    hourly_yen: StrictInt | None = None


class EntryUpdate(BaseModel):
    model_config = ConfigDict(extra="forbid")
    kind: Literal["shift", "event"]
    title: str
    start: str
    end: str
    break_minutes: StrictInt = 0
    hourly_yen: StrictInt | None = None


def create_router(resolver=resolve_home):
    router = APIRouter(dependencies=[Depends(require_session)])

    def invoke(profile: str | None, action):
        try:
            home, name = resolver(profile)
            return action(CalendarStore(home=home), home, name)
        except CalendarError as error:
            raise HTTPException(error.status, detail={"code": error.code, "message": error.message}) from None
        except (sqlite3.Error, OSError):
            raise HTTPException(503, detail={"code": "storage_unavailable"}) from None

    @router.get("/month")
    def month_entries(month: str | None = None, profile: str | None = None):
        return invoke(profile, lambda store, home, name: store.month_payload(month))

    @router.post("/entries")
    def add_entry(body: EntryCreate, profile: str | None = None):
        return invoke(
            profile,
            lambda store, home, name: {
                "entry": store.add(
                    entry_id=body.id,
                    kind=body.kind,
                    title=body.title,
                    start=body.start,
                    end=body.end,
                    break_minutes=body.break_minutes,
                    hourly_yen=body.hourly_yen,
                )
            },
        )

    @router.put("/entries/{entry_id}")
    def edit_entry(entry_id: str, body: EntryUpdate, profile: str | None = None):
        return invoke(
            profile,
            lambda store, home, name: {
                "entry": store.edit(
                    entry_id=entry_id,
                    kind=body.kind,
                    title=body.title,
                    start=body.start,
                    end=body.end,
                    break_minutes=body.break_minutes,
                    hourly_yen=body.hourly_yen,
                )
            },
        )

    @router.delete("/entries/{entry_id}")
    def delete_entry(entry_id: str, profile: str | None = None):
        return invoke(profile, lambda store, home, name: store.delete(entry_id))

    return router
