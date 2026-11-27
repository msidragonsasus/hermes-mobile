import hashlib
import importlib.util
import json
import sys
import time
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from career_core.api import create_router
from career_core.company_data import CompanyDataHub
from career_core.company_data_tools import READ_TOOL, WRITE_TOOL, register_company_data_tools
from career_core.coach_store import CoachStore
from career_core.coach_tools import RUNTIME_TOOLS
from career_core.home import HomeView
from career_core.locking import job_lock
from career_core.store import CareerError, Store
from career_core.threads import create_thread, list_threads

ITEM = "a" * 32
NOTE = {"title": "会社説明会", "category": "面接対策", "tags": ["説明会", "成長"],
        "source_url": "https://example.test/company", "body": "資本構成\n働き方のメモ"}
UPDATE = {"action": "update", "company_id": "one", "item_id": ITEM, "expected_version": 1}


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


@pytest.fixture
def data_tools(store):
    tools = {}
    register_company_data_tools(lambda **tool: tools.update({tool["name"]: tool}), lambda: store, serialize=False)
    return tools


def test_update_full_payload_and_partial_metadata_preserve_latest_fields(data_tools):
    read = data_tools[READ_TOOL]["handler"]
    write = data_tools[WRITE_TOOL]["handler"]
    schema = data_tools[WRITE_TOOL]["schema"]["parameters"]
    assert schema["required"] == ["action", "company_id", "item_id"]
    assert "update" in schema["properties"]["action"]["enum"]
    assert write(dict(NOTE, action="create", company_id="one", item_id=ITEM))["version"] == 1

    revised = {"title": "応募条件", "category": "募集情報", "tags": ["選考"],
               "source_url": "https://example.test/recruit", "body": "募集案内を更新"}
    assert write(dict(UPDATE, **revised))["version"] == 2
    request = {"action": "get", "company_id": "one", "item_id": ITEM}
    item = read(request)
    assert {key: item[key] for key in revised} == revised
    assert write(dict(UPDATE, expected_version=2, body="本文だけ更新"))["version"] == 3
    item = read(request)
    assert {key: item[key] for key in revised} == dict(revised, body="本文だけ更新")
    assert write(dict(UPDATE, expected_version=3, tags=[], source_url=""))["version"] == 4
    item = read(request)
    assert {key: item[key] for key in revised} == dict(revised, body="本文だけ更新", tags=[], source_url="")


def test_update_conflict_and_missing_item(data_tools, store):
    write = data_tools[WRITE_TOOL]["handler"]
    assert write(dict(UPDATE, body="不明な項目")) == {"error": "company_data_not_found"}
    hub = CompanyDataHub(store)
    hub.create("one", dict(NOTE, id=ITEM))
    assert write(dict(UPDATE, body="最新版"))["version"] == 2
    assert write(dict(UPDATE, title="古い版からの修正")) == {"error": "company_data_conflict"}
    assert hub.get("one", ITEM)["body"] == "最新版"
    hub.change("one", ITEM, 2)
    assert write(dict(UPDATE, expected_version=2, body="削除済み")) == {"error": "company_data_not_found"}


def test_update_rejects_change_between_read_and_write(data_tools, store, monkeypatch):
    hub = CompanyDataHub(store)
    hub.create("one", dict(NOTE, id=ITEM))
    get = CompanyDataHub.get

    def get_before_concurrent_change(self, company_id, item_id):
        current = get(self, company_id, item_id)
        hub.change(company_id, item_id, current["version"], append="別の操作で追記")
        return current

    monkeypatch.setattr(CompanyDataHub, "get", get_before_concurrent_change)
    assert data_tools[WRITE_TOOL]["handler"](dict(UPDATE, title="タイトル更新")) == {
        "error": "company_data_conflict"
    }
    current = get(hub, "one", ITEM)
    assert current["title"] == NOTE["title"] and current["body"].endswith("別の操作で追記")


@pytest.mark.parametrize("overrides", [
    {}, {"body": "修正", "expected_version": None}, {"body": "修正", "expected_version": True},
    {"body": "修正", "expected_version": "1"}, {"body": "修正", "expected_version": 0},
    {"body": "修正", "company_id": None}, {"body": "修正", "item_id": 1},
    {"title": 1}, {"category": None}, {"tags": "ES"}, {"tags": [1]}, {"source_url": []},
    {"body": []}, {"body": "  "},
])
def test_update_invalid_arguments(data_tools, store, overrides):
    hub = CompanyDataHub(store)
    original = hub.create("one", dict(NOTE, id=ITEM))
    assert data_tools[WRITE_TOOL]["handler"](dict(UPDATE, **overrides)) == {"error": "invalid_company_data"}
    assert hub.get("one", ITEM) == original


def test_create_and_append_require_action_fields(data_tools):
    write = data_tools[WRITE_TOOL]["handler"]
    identity = {"company_id": "one", "item_id": ITEM}
    for request in ({"action": "create", "title": "新規資料"}, {"action": "append", "expected_version": 1},
                    {"action": "append", "body": "補足"}, {"action": "update", "body": "修正"}):
        assert write(dict(identity, **request)) == {"error": "invalid_company_data"}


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


@pytest.fixture
def plugin_tools(store, monkeypatch):
    monkeypatch.setenv("CAREER_DATA_DIR", str(store.directory))
    root = Path(__file__).resolve().parents[1]
    spec = importlib.util.spec_from_file_location("career_plugin_for_data_test", root / "__init__.py",
                                                  submodule_search_locations=[str(root)])
    plugin = importlib.util.module_from_spec(spec)
    monkeypatch.setitem(sys.modules, spec.name, plugin)
    spec.loader.exec_module(plugin)
    specialist = __import__(spec.name + ".specialist_api", fromlist=["register_specialist_tools"])
    custom_toolset = Mock()
    monkeypatch.setitem(sys.modules, "toolsets", SimpleNamespace(create_custom_toolset=custom_toolset))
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
    assert custom_toolset.call_args.args[0] == "career_coach"
    assert set(custom_toolset.call_args.kwargs["tools"]) == set(RUNTIME_TOOLS) <= main.keys()
    return main, tools, read_only


def test_main_and_specialist_tools_share_workspace_and_bound_reads(plugin_tools, client, monkeypatch):
    main, tools, read_only = plugin_tools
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


def test_es_round_trip_through_main_and_read_only_specialist(plugin_tools):
    main, _, read_only = plugin_tools
    read = read_only[READ_TOOL]
    write = main[WRITE_TOOL]
    company = read({"action": "companies", "query": "テスト社"})["companies"][0]
    request = {"company_id": company["id"], "item_id": ITEM}
    body = "## 設問\n志望理由を述べてください。\n\n## 字数\n上限: 200字\n\n## 本文\n改善を続ける姿勢に共感しました。"
    saved = json.loads(write(dict(request, action="create", title="ES: 志望動機", category="ES", tags=["ES"], body=body)))
    listing = read({"action": "list", "company_id": company["id"], "query": "ES"})
    assert [(item["id"], item["category"]) for item in listing["items"]] == [(ITEM, "ES")]
    item = read(dict(request, action="get"))
    assert item["body"] == body and item["version"] == saved["version"] == 1
    assert WRITE_TOOL not in read_only
    revised = body.replace("改善を続ける姿勢", "現場の改善を支える姿勢")
    assert json.loads(write(dict(request, action="update", body=revised, expected_version=item["version"])))["version"] == 2
    item = read(dict(request, action="get"))
    assert (item["id"], item["category"], item["tags"], item["body"], item["version"]) == (ITEM, "ES", ["ES"], revised, 2)


def test_coach_company_data_tools_respect_run_and_company_scope(plugin_tools, store, monkeypatch):
    from career_core import native_coach

    monkeypatch.setattr(native_coach, "native_store", lambda: store)
    main, _, _ = plugin_tools
    CoachStore(store)
    hub = CompanyDataHub(store)
    hub.create("one", dict(NOTE, id=ITEM))
    now = "2026-11-27T00:00:00+00:00"
    with store.transaction() as db:
        for run_id, kind in (("scoped", "message"), ("daily", "daily")):
            db.execute("INSERT INTO coach_runs(id,profile,kind,state,request,created_at,updated_at,thread_id) "
                       "VALUES(?,?,?,'running',?,?,?,'global')",
                       (run_id, "default", kind, json.dumps({"scope": {"company_id": "one"}}), now, now))

    def call(tool, run, args):
        return json.loads(main[tool](args, session_id="career-run:" + run, task_id=run))

    assert call(READ_TOOL, "scoped", {"action": "companies"})["companies"] == [{"id": "one", "name": "テスト社"}]
    assert call(READ_TOOL, "scoped", {"action": "list", "company_id": "two"}) == {"error": "company_data_scope_conflict"}
    assert call(WRITE_TOOL, "scoped", dict(UPDATE, company_id="two", body="別の企業")) == {"error": "company_data_scope_conflict"}
    assert call(WRITE_TOOL, "daily", dict(UPDATE, body="定期作業")) == {"error": "daily_scope"}
    assert call(WRITE_TOOL, "scoped", dict(UPDATE, body="校正済み"))["version"] == 2
    with store.transaction() as db:
        db.execute("UPDATE coach_runs SET cancel_requested=1 WHERE id='scoped'")
    assert call(WRITE_TOOL, "scoped", dict(UPDATE, expected_version=2, body="キャンセル済み")) == {"error": "run_inactive"}
    assert hub.get("one", ITEM)["body"] == "校正済み"


def test_native_coach_company_data_uses_authorized_profile_store(plugin_tools, store, monkeypatch, tmp_path):
    from career_core import native_coach

    home = tmp_path / "profile"
    home.mkdir()
    (home / "career-coach.json").write_text(json.dumps({"data_directory": str(store.directory)}), encoding="utf-8")
    monkeypatch.setenv("CAREER_DATA_DIR", str(tmp_path / "other-store"))
    monkeypatch.setattr(native_coach, "host_identity", lambda: (native_coach.PROFILE, home))
    native_coach.NativeCoach(store)
    hub = CompanyDataHub(store)
    hub.create("one", dict(NOTE, id=ITEM))
    main, _, _ = plugin_tools
    args = dict(UPDATE, body="企業別相談で更新")
    assert json.loads(main[WRITE_TOOL](args, session_id="chat")) == {"error": "coach_run_required"}

    now = "2026-11-27T00:00:00+00:00"
    with store.transaction() as db:
        store.set_meta(db, "coach_native_profiles", {native_coach.PROFILE: {"home": str(home), "owner": "default"}})
        db.execute("INSERT INTO coach_runs(id,profile,kind,state,request,created_at,updated_at,thread_id) "
                   "VALUES('native','default','native','running',?,?,?,'global')",
                   (json.dumps({"scope": {"company_id": "one"}}), now, now))
        db.execute("INSERT INTO coach_native_turns VALUES('native',?,'chat','turn','owner',?)",
                   (native_coach.PROFILE, time.time() + 60))
    assert json.loads(main[WRITE_TOOL](args, session_id="chat", task_id="turn"))["version"] == 2
    assert hub.get("one", ITEM)["body"] == args["body"]
    assert not (tmp_path / "other-store").exists()


@pytest.mark.parametrize("relative_path", [
    "skills/company-data/SKILL.md",
    "coach_skills/HERMES.md",
    "coach_skills/draft-jp-entry-sheets/SKILL.md",
    "coach_skills/review-jp-entry-sheets/SKILL.md",
    "coach_skills/proofread-jp-entry-sheets/SKILL.md",
])
def test_es_skill_save_instructions(relative_path):
    instructions = (Path(__file__).resolve().parents[1] / relative_path).read_text(encoding="utf-8")
    assert WRITE_TOOL in instructions and 'category: "ES"' in instructions
    assert READ_TOOL in instructions and "expected_version" in instructions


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
