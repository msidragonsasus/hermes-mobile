import hashlib
import importlib.util
import json
import sys
from pathlib import Path
from unittest.mock import Mock

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from career_core.api import create_router
from career_core.company_data import CompanyDataHub
from career_core.company_data_tools import READ_TOOL, WRITE_TOOL
from career_core.coach_store import CoachStore
from career_core.home import HomeView
from career_core.locking import job_lock
from career_core.store import CareerError, Store
from career_core.threads import create_thread, list_threads

ITEM = "a" * 32
NOTE = {"title": "会社説明会", "category": "面接対策", "tags": ["説明会", "成長"],
        "source_url": "https://example.test/company", "body": "資本構成\n働き方のメモ"}


@pytest.fixture
def store(tmp_path):
    store = Store(tmp_path)
    with store.transaction() as db:
        store.put(db, "companies", "one", 0, {"name": "テスト社"})
        store.put(db, "companies", "two", 0, {"name": "Example Corp."})
        store.put(db, "companies", "deleted", 0, {"name": "前の会社", "deleted_at": "2026-01-01"})
    return store


@pytest.fixture
def client(store):
    app = FastAPI()
    app.state.auth_required = True

    @app.middleware("http")
    async def verified_session(request, call_next):
        if request.cookies.get("owner") == "fixture":
            request.state.session = {"id": "fixture"}
        return await call_next(request)

    app.include_router(create_router(lambda: store))
    return TestClient(app)


def test_crud_search_retry_and_isolation(client, store):
    base = "/companies/one/data"
    assert client.get(base).status_code == 401
    assert client.post(base, json=NOTE).status_code == 401
    client.cookies.set("owner", "fixture")
    assert client.post(base, json=NOTE, headers={"origin": "https://other.test"}).status_code == 403
    assert client.get(base).json() == {"items": [], "total": 0, "next_offset": None}
    payload = dict(NOTE, id=ITEM)
    first = client.post(base, json=payload).json()
    assert first["version"] == 1 and first["body"] == NOTE["body"]
    assert client.post(base, json=payload).json() == first
    assert client.post(base, json=dict(payload, body="別の本文")).status_code == 409
    route = f"{base}/{ITEM}"
    assert client.get(route).json() == first
    assert client.get(f"/companies/two/data/{ITEM}").status_code == 404
    assert client.get("/companies/deleted/data").status_code == 404
    assert client.get("/companies/missing/data").status_code == 404
    for query in ("会社説明", "対策", "成長", "資本構成", "EXAMPLE.TEST"):
        found = client.get(base, params={"query": query}).json()["items"]
        assert [row["id"] for row in found] == [ITEM]
        assert "body" not in found[0] and found[0]["preview"] == "資本構成 働き方のメモ"
    assert client.get(base, params={"query": "一致しない"}).json()["total"] == 0
    changed = client.put(route, json=dict(NOTE, expected_version=1, body="更新済み")).json()
    assert (changed["version"], changed["body"]) == (2, "更新済み")
    assert changed["updated_at"] >= first["updated_at"]
    assert CompanyDataHub(Store(store.directory)).get("one", ITEM) == changed
    assert client.put(route, json=dict(NOTE, expected_version=1)).status_code == 409
    assert client.delete(route, params={"expected_version": 1}).status_code == 409
    assert client.delete(route, params={"expected_version": 2}).json() == {"deleted": True}
    assert client.delete(route, params={"expected_version": 2}).json() == {"deleted": True}
    assert client.get(route).status_code == 404
    assert client.post(base, json=payload).status_code == 409
    persisted = next((store.directory / "company-data").glob("*/*.json")).read_text(encoding="utf-8")
    assert "更新済み" not in persisted and "deleted_at" in persisted


def test_page_excerpt_bounds_and_no_query_or_fragment_saved(client):
    base = "/companies/one/data"
    client.cookies.set("owner", "fixture")
    url = "https://portal.example.test/notices/list?session=synthetic#fragment"
    result = client.post(f"{base}/page-excerpts", json=dict(NOTE, source_url=url)).json()
    assert result["source"] == "mypage"
    assert result["source_url"] == "https://portal.example.test/notices/list"
    assert client.get(f"{base}/{result['id']}").json() == result
    invalid = [{"id": "../escape"}, {"body": "x" * 24001}, {"body": "\u0000"}, {"title": "  "},
               {"source_url": "https://user:secret@portal.example.test"}, {"source_url": "javascript:alert(1)"},
               {"source_url": "https://portal.example.test:99999"}, {"tags": ["x"] * 13}, {"raw_html": "<body>"}]
    for fields in invalid:
        assert client.post(base, json=dict(NOTE, **fields)).status_code == 400
    assert client.post(f"{base}/page-excerpts", json=dict(NOTE, source_url="http://portal.example.test/")).status_code == 400
    assert client.post(base, content=b"x" * 160001).status_code == 413
    assert client.get(base, params={"limit": 51}).status_code == 400
    assert client.get(base, params={"offset": -1}).status_code == 400


def test_lock_rejects_concurrent_writer_and_pages_are_sorted(store):
    hub = CompanyDataHub(store)
    one = hub.create("one", dict(NOTE, id=ITEM))
    two = hub.create("one", dict(NOTE, title="次の資料"))
    assert hub.list("one", limit=1)["items"][0]["id"] == two["id"]
    second = hub.list("one", offset=1, limit=1)
    assert second["items"][0]["id"] == one["id"] and second["next_offset"] is None
    lock = next(hub.root.glob("*/.lock"))
    with job_lock(lock) as acquired:
        assert acquired
        with pytest.raises(CareerError, match="company_data_busy"):
            hub.change("one", ITEM, 1, append="競合する書き込み")
    assert hub.get("one", ITEM) == one
    assert hub.change("one", ITEM, 1, append="追記")["body"] == NOTE["body"] + "\n\n追記"


def test_workspace_path_uses_company_hash_and_rejects_symlinks(store, tmp_path):
    hub = CompanyDataHub(store)
    company_id = "../企業"
    with store.transaction() as db:
        store.put(db, "companies", company_id, 0, {"name": "海外社"})
    hub.create(company_id, dict(NOTE, id=ITEM))
    expected = hub.root / hashlib.sha256(company_id.encode()).hexdigest() / (ITEM + ".json")
    assert json.loads(expected.read_text(encoding="utf-8"))["company_id"] == company_id
    target = tmp_path / "outside.json"
    target.write_text("outside", encoding="utf-8")
    link = expected.with_name("b" * 32 + ".json")
    try:
        link.symlink_to(target)
    except OSError as error:
        pytest.skip(f"Host cannot create a symlink: {error.winerror if hasattr(error, 'winerror') else error.errno}")
    with pytest.raises(CareerError, match="company_data_unavailable"):
        hub.create(company_id, dict(NOTE, id=link.stem))
    assert target.read_text(encoding="utf-8") == "outside"


def test_main_and_specialist_tools_share_workspace_and_bound_reads(store, client, monkeypatch):
    monkeypatch.setenv("CAREER_DATA_DIR", str(store.directory))
    root = Path(__file__).resolve().parents[1]
    spec = importlib.util.spec_from_file_location("career_plugin_for_data_test", root / "__init__.py",
                                                  submodule_search_locations=[str(root)])
    plugin = importlib.util.module_from_spec(spec)
    monkeypatch.setitem(sys.modules, spec.name, plugin)
    spec.loader.exec_module(plugin)
    specialist = __import__(spec.name + ".specialist_api", fromlist=["register_specialist_tools"])
    ctx = Mock()
    plugin.register(ctx)
    main = {call.kwargs["name"]: call.kwargs["handler"] for call in ctx.register_tool.call_args_list}
    assert any(call.kwargs["name"] == "company-data" and call.kwargs["path"].is_file()
               for call in ctx.register_skill.call_args_list)
    tools = {}
    specialist.register_specialist_tools(lambda name, schema, handler: tools.update({name: handler}))
    assert set(tools) == {READ_TOOL, WRITE_TOOL, "career_read", "career_propose"}
    read_only = {}
    specialist.register_specialist_tools(lambda name, schema, handler: read_only.update({name: handler}), access="read")
    assert set(read_only) == {READ_TOOL, "career_read"}
    assert json.loads(read_only["career_read"]({"kind": "companies", "id": "one"}))["entities"][0]["id"] == "one"
    assert json.loads(tools["career_propose"]({"kind": "company_mail_senders"}))["error"] == "invalid_proposal"
    assert tools[READ_TOOL]({"action": "companies", "query": "example"})["companies"] == [{"id": "two", "name": "Example Corp."}]
    assert len(tools[READ_TOOL]({"action": "companies"})["companies"]) == 2
    assert json.loads(main[WRITE_TOOL](dict(NOTE, action="create", company_id="one")))["error"] == "invalid_company_data"
    main_item = json.loads(main[WRITE_TOOL](dict(NOTE, action="create", company_id="one", item_id=ITEM, body="長" * 6500)))
    assert main_item["id"] == ITEM
    request = {"action": "get", "company_id": "one", "item_id": ITEM}
    first = tools[READ_TOOL](request)
    assert len(first["body"]) == first["next_offset"] == 6000
    assert first["source"] == "agent"
    assert len(tools[READ_TOOL](dict(request, offset=first["next_offset"]))["body"]) == 500
    assert tools[WRITE_TOOL](dict(request, action="append", expected_version=1, body=None))["error"] == "invalid_company_data"
    assert tools[WRITE_TOOL](dict(request, action="append", expected_version=1, body="追記"))["version"] == 2
    client.cookies.set("owner", "fixture")
    assert client.get(f"/companies/one/data/{ITEM}").json()["body"].endswith("\n\n追記")
    monkeypatch.delenv("CAREER_DATA_DIR")
    assert tools[READ_TOOL]({"action": "companies"})["error"] == "career_store_unavailable"


def test_company_replies_hidden_from_home_and_history_kept(store):
    coach = CoachStore(store)
    scoped = create_thread(coach, {"title": "旧企業相談", "company_id": "one", "operation_id": "company-thread"}, "default")
    stamp = "2026-11-27T00:00:00+00:00"
    with store.transaction() as db:
        for run_id, thread in (("general", "global"), ("scoped", scoped["id"]), ("legacy", "company:one")):
            db.execute("INSERT INTO coach_runs(id,profile,kind,state,request,created_at,updated_at,thread_id) VALUES(?,?,?,?,?,?,?,?)",
                       (run_id, "default", "message", "completed", "{}", stamp, stamp, thread))
            db.execute("INSERT INTO coach_messages(id,profile,run_id,role,text,created_at) VALUES(?,?,?,?,?,?)",
                       ("reply:" + run_id, "default", run_id, "assistant", "保存された返答", stamp))
    home = HomeView(store).read()
    assert [row["id"] for row in home["items"] if row["id"].startswith("reply:")] == ["reply:general"]
    assert {"global", scoped["id"], "company:one"} <= {row["id"] for row in list_threads(coach, "default")["threads"]}
    with store.connect() as db:
        assert db.execute("SELECT count(*) FROM coach_messages").fetchone()[0] == 3
