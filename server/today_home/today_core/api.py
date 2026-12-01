import json
import logging
import os
import re
import tempfile
from pathlib import Path
import threading
from urllib.parse import urlsplit

from fastapi import APIRouter, Body, Depends, HTTPException, Request
from pydantic import BaseModel, ConfigDict, Field, StrictBool, ValidationError

from . import sources
from .credentials import ManabaCredentialStore

from .runtime import synthesize
from .store import PlanError, PlanStore

try:
    from hermes_cli.plugin_host_http_auth import admitted_for_sensitive_route
except ImportError:
    admitted_for_sensitive_route = None


def resolve_home(profile):
    from hermes_cli.profiles import get_profile_dir, profile_exists
    from hermes_constants import get_hermes_home, profile_name_for_home
    import os
    if os.environ.get("HERMES_PLUGIN_HOST_PROCESS") == "1":
        home = get_hermes_home()
        actual = profile_name_for_home(home)
        if profile and profile != actual:
            raise PlanError("profile_mismatch", 403)
        return home, actual
    profile = profile or "default"
    if not re.fullmatch(r"[a-zA-Z0-9_-]{1,80}", profile) or not profile_exists(profile):
        raise PlanError("profile_missing", 404)
    return get_profile_dir(profile), profile


def require_session(request: Request):
    # The core has already validated native tickets, sessions or private host IPC.
    # Reuse its route guard; never re-consume tickets or trust principal shape.
    if admitted_for_sensitive_route is None:
        raise HTTPException(503, detail={"code": "standard_auth_unavailable"})
    if not admitted_for_sensitive_route(request):
        raise HTTPException(401, detail={"code": "dashboard_session_required"})
    origin = request.headers.get("origin")
    if request.method != "GET" and origin and urlsplit(origin).netloc != request.url.netloc:
        raise HTTPException(403, detail={"code": "cross_origin_write"})


logger = logging.getLogger(__name__)

class Refresh(BaseModel):
    model_config = ConfigDict(extra="forbid")
    request_id: str
    automatic: StrictBool = False


class Settings(BaseModel):
    model_config = ConfigDict(extra="forbid")
    email: str
    manaba_url: str
    enabled: StrictBool


class Interest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    interested: StrictBool


class Completion(BaseModel):
    model_config = ConfigDict(extra="forbid")
    done: StrictBool


class ManabaCookie(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)
    name: str = Field(min_length=1, max_length=256, pattern=r"^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")
    value: str = Field(max_length=4096)
    domain: str | None = Field(None, max_length=253)
    path: str = Field("/", max_length=1024)
    secure: StrictBool = True
    http_only: StrictBool = False
    expires: float = -1
    same_site: str = Field("Lax", max_length=6)


class ManabaSession(BaseModel):
    model_config = ConfigDict(extra="forbid")
    url: str = Field(max_length=2048)
    cookies: list[ManabaCookie] = Field(min_length=1, max_length=100)


class ManabaCredentials(BaseModel):
    model_config = ConfigDict(extra="forbid")
    login_id: str = Field(min_length=1, max_length=500)
    password: str = Field(min_length=1, max_length=2000)


def save_manaba_session(store, payload, verifier):
    url = store.settings()["manaba_url"]
    if not url:
        raise PlanError("setup_required", 409)
    try:
        body = ManabaSession.model_validate(payload)
        origin, supplied = urlsplit(url), urlsplit(body.url)
        if supplied.scheme != "https" or supplied.netloc != origin.netloc:
            raise ValueError()
        host = origin.hostname
        cookies = []
        for cookie in body.cookies:
            domain = cookie.domain.lower() if cookie.domain is not None else host
            bare = domain.removeprefix(".")
            if (not bare or not re.fullmatch(r"[a-z0-9-]+(?:\.[a-z0-9-]+)*", bare)
                    or not (host == bare or host.endswith("." + bare) or bare.endswith("." + host))
                    or not cookie.path.startswith("/") or any(ord(c) < 32 for c in cookie.value + cookie.path)):
                raise ValueError()
            same_site = cookie.same_site.capitalize()
            if same_site not in {"Strict", "Lax", "None"}:
                raise ValueError()
            cookies.append(dict(name=cookie.name, value=cookie.value, domain=domain, path=cookie.path,
                                secure=cookie.secure, httpOnly=cookie.http_only, expires=cookie.expires, sameSite=same_site))
    except (ValidationError, ValueError):
        raise PlanError("invalid_manaba_session") from None
    fd, filename = tempfile.mkstemp(dir=store.root, prefix=".manaba-", suffix=".json")
    path = Path(filename)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as output:
            json.dump(dict(cookies=cookies, origins=[]), output)
        try:
            count = verifier(path, url)
            if type(count) is not int or count < 0:
                raise ValueError()
        except PlanError:
            raise
        except Exception:
            raise PlanError("manaba_login_not_confirmed", 422) from None
        store.update_manaba_session(path, url)
        return dict(ok=True, session_saved=True, assignment_count=count)
    finally:
        path.unlink(missing_ok=True)


def save_manaba_credentials(store, home, payload, auto_login):
    url = store.settings()["manaba_url"]
    if not url:
        raise PlanError("setup_required", 409)
    try:
        body = ManabaCredentials.model_validate(payload)
        login_id = body.login_id.strip()
        if not login_id:
            raise ValueError()
    except (ValidationError, ValueError):
        raise PlanError("invalid_manaba_credentials") from None

    temp_path, count = auto_login(url, login_id, body.password, store.root)
    try:
        ManabaCredentialStore(home).write(url, login_id, body.password)
        store.update_manaba_session(temp_path, url)
        return dict(ok=True, session_saved=True, credentials_saved=True, assignment_count=count)
    finally:
        Path(temp_path).unlink(missing_ok=True)


def login_manaba_saved(store, home, auto_login):
    url = store.settings()["manaba_url"]
    if not url:
        raise PlanError("setup_required", 409)
    saved = ManabaCredentialStore(home).read()
    if saved.get("manaba_url") != url:
        raise PlanError("setup_changed", 409)
    temp_path, count = auto_login(url, saved["login_id"], saved["password"], store.root)
    try:
        store.update_manaba_session(temp_path, url)
        return dict(ok=True, session_saved=True, credentials_saved=True, assignment_count=count)
    finally:
        Path(temp_path).unlink(missing_ok=True)


def create_router(
    resolver=resolve_home,
    model=synthesize,
    launch=None,
    manaba_verifier=sources.verify_manaba_session,
    manaba_auto_login=sources.login_manaba_with_credentials,
    manaba_prepare=sources.manaba,
):
    router = APIRouter(dependencies=[Depends(require_session)])

    def invoke(profile, action):
        try:
            home, name = resolver(profile)
            return action(PlanStore(home), home, name)
        except PlanError as error:
            raise HTTPException(error.status, detail={"code": error.code}) from None

    def run(store, home, profile, request_id):
        try:
            try:
                # Only this service holds the credential key; the gateway that runs the agent does
                # not. Renew the manaba session here, before the agent reads it.
                manaba_prepare(home, store.settings())
            except Exception:
                logger.warning("manaba session could not be prepared")
            answer = model(profile, store, request_id)
            inputs = store.cached_inputs(request_id)
            store.finish(request_id, inputs, answer)
        except Exception:
            store.fail(request_id)

    @router.get("/plan")
    def plan(profile: str | None = None):
        return invoke(profile, lambda store, home, name: store.snapshot())

    @router.get("/settings")
    def settings(profile: str | None = None):
        return invoke(profile, lambda store, home, name: store.settings())

    @router.put("/settings")
    def configure(body: Settings, profile: str | None = None):
        return invoke(profile, lambda store, home, name: store.configure(body.model_dump()))

    @router.post("/refresh")
    def refresh(body: Refresh, profile: str | None = None):
        def start(store, home, name):
            if store.begin(body.request_id, body.automatic):
                if launch:
                    launch(lambda: run(store, home, name, body.request_id))
                else:
                    threading.Thread(target=run, args=(store, home, name, body.request_id), daemon=True).start()
            return store.snapshot()
        return invoke(profile, start)

    @router.get("/tasks/{identity}/source")
    def task_source(identity: str, profile: str | None = None):
        return invoke(profile, lambda store, home, name: sources.task_source_detail(home, store, identity))

    @router.get("/manaba/status")
    def manaba_status(profile: str | None = None):
        return invoke(profile, lambda store, home, name: store.manaba_status())

    @router.post("/manaba/session")
    def save_session(body: object = Body(...), profile: str | None = None):
        # Validate inside invoke to keep cookie values out of validation diagnostics.
        return invoke(profile, lambda store, home, name: save_manaba_session(store, body, manaba_verifier))

    @router.delete("/manaba/session")
    def delete_session(profile: str | None = None):
        def remove(store, home, name):
            store.update_manaba_session()
            return dict(ok=True, session_saved=False)
        return invoke(profile, remove)

    @router.post("/manaba/credentials")
    def save_credentials(body: object = Body(...), profile: str | None = None):
        # Validate inside invoke to keep password values out of validation diagnostics.
        return invoke(profile, lambda store, home, name: save_manaba_credentials(store, home, body, manaba_auto_login))

    @router.post("/manaba/login")
    def auto_login(profile: str | None = None):
        return invoke(profile, lambda store, home, name: login_manaba_saved(store, home, manaba_auto_login))

    @router.delete("/manaba/credentials")
    def delete_credentials(profile: str | None = None):
        def remove(store, home, name):
            ManabaCredentialStore(home).delete()
            return dict(ok=True, credentials_saved=False)
        return invoke(profile, remove)

    @router.put("/tasks/{identity}/interest")
    def interest(identity: str, body: Interest, profile: str | None = None):
        def update(store, home, name):
            store.interest(identity, body.interested)
            return store.snapshot()
        return invoke(profile, update)

    @router.patch("/tasks/{identity}")
    def complete(identity: str, body: Completion, profile: str | None = None):
        def update(store, home, name):
            store.complete(identity, body.done)
            return store.snapshot()
        return invoke(profile, update)

    return router
