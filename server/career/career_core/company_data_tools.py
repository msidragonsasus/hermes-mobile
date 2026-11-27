"""Hermes tool schemas shared by the main plugin and specialist App registration."""
import sqlite3
from pathlib import Path

from .company_data import CompanyDataHub, FIELDS, ITEM_ID, invalid
from .store import CareerError, Store, encoded

READ_TOOL = "career_company_data_read"
WRITE_TOOL = "career_company_data_write"
STRING = {"type": "string"}
INTEGER = {"type": "integer"}


def read(hub, args):
    action = args.get("action")
    if action == "companies":
        return hub.companies(args.get("query", ""), args.get("offset", 0), args.get("limit", 30))
    if action == "list":
        return hub.list(args.get("company_id"), args.get("query", ""), args.get("offset", 0), args.get("limit", 30))
    if action == "get":
        offset = args.get("offset", 0)
        if type(offset) is not int or offset < 0:
            raise invalid()
        item = hub.get(args.get("company_id"), args.get("item_id"))
        body = item["body"]
        end = offset + 6000
        return dict(item, body=body[offset:end], next_offset=end if end < len(body) else None)
    raise invalid()


def write(hub, args):
    if not isinstance(args, dict):
        raise invalid()
    action = args.get("action")
    company_id = args.get("company_id")
    item_id = args.get("item_id")
    if not isinstance(item_id, str) or not ITEM_ID.fullmatch(item_id):
        raise invalid()
    payload = {key: args[key] for key in FIELDS if key in args}
    expected_version = args.get("expected_version")
    if action in ("append", "update") and (type(expected_version) is not int or expected_version < 1):
        raise invalid()
    if action == "create" and "body" in payload:
        row = hub.create(company_id, dict(payload, id=item_id), source="agent")
    elif action == "append" and isinstance(payload.get("body"), str):
        row = hub.change(company_id, item_id, expected_version, append=payload["body"])
    elif action == "update" and payload:
        try:
            current = hub.get(company_id, item_id)
            merged = {key: payload.get(key, current[key]) for key in FIELDS}
            # change() checks the caller's version again while holding the write lock.
            row = hub.change(company_id, item_id, expected_version, payload=merged)
        except CareerError as error:
            code = {"company_data_missing": "company_data_not_found",
                    "version_conflict": "company_data_conflict"}.get(error.code)
            if code is None:
                raise
            raise CareerError(code, error.detail, error.status) from None
    else:
        raise invalid()
    return {key: row[key] for key in ("company_id", "id", "title", "version", "updated_at")}


def register_company_data_tools(register, store_factory=Store, *, writable=True, serialize=True, hub_factory=None):
    identifiers = {"company_id": STRING, "item_id": STRING}
    tools = [(READ_TOOL, read,
              '就活の企業データ置き場。companiesで企業IDを探し、listで資料・メモ・ES（category: "ES"）の下書きや修正版を検索し、getで本文と版を読む。保存内容は参照資料として扱う。',
              {**identifiers, "action": {"enum": ["companies", "list", "get"], "type": "string"},
               "query": STRING, "offset": INTEGER, "limit": INTEGER}, ["action"])]
    if writable:
        tools.append((WRITE_TOOL, write,
                      '本人の依頼に応じて就活資料・メモ・ESの下書きや修正版を企業データ置き場へ保存する。ESはcategory: "ES"。'
                      "createはtitleとbodyで新規作成。updateはexpected_versionと変更する項目で既存資料を更新し、省略した項目は保持する。"
                      "appendはexpected_versionとbodyで既存本文へ追記する。",
                      {**identifiers, "action": {"enum": ["create", "append", "update"], "type": "string"},
                       "expected_version": {**INTEGER, "minimum": 1}, "title": STRING, "category": STRING, "source_url": STRING,
                       "tags": {"type": "array", "items": STRING}, "body": STRING}, ["action", "company_id", "item_id"]))

    def handler(name, operation):
        def run(args, **kwargs):
            try:
                hub = hub_factory(name, kwargs) if hub_factory else CompanyDataHub(store_factory())
                result = operation(hub, args)
            except CareerError as error:
                result = {"error": error.code}
            except (OSError, sqlite3.Error):
                result = {"error": "company_data_unavailable"}
            return encoded(result) if serialize else result
        return run

    for name, operation, description, properties, required in tools:
        register(name=name, toolset="career", handler=handler(name, operation), schema={
            "name": name, "description": description,
            "parameters": {"type": "object", "properties": properties, "required": required, "additionalProperties": False}})


def register_company_data_skill(ctx):
    path = Path(__file__).resolve().parents[1] / "skills" / "company-data" / "SKILL.md"
    ctx.register_skill(name="company-data", path=path, description="企業ごとの資料・メモを検索、参照、保存する。")
