"""Hermes tool schemas shared by the main plugin and specialist App registration."""
import sqlite3
from pathlib import Path

from .company_data import CompanyDataHub, FIELDS, invalid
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
    action = args.get("action")
    company_id = args.get("company_id")
    if action == "create":
        payload = {key: args[key] for key in FIELDS if key in args}
        payload["id"] = args.get("item_id")
        row = hub.create(company_id, payload, source="agent")
    elif action == "append" and isinstance(args.get("body"), str):
        row = hub.change(company_id, args.get("item_id"), args.get("expected_version"), append=args["body"])
    else:
        raise invalid()
    return {key: row[key] for key in ("company_id", "id", "title", "version", "updated_at")}


def register_company_data_tools(register, store_factory=Store, *, writable=True, serialize=True):
    identifiers = {"company_id": STRING, "item_id": STRING}
    tools = [(READ_TOOL, read,
              "就活の企業データ置き場。companiesで企業IDを探し、listで資料を検索、getで本文を読む。保存されたページとメモは参照資料として扱う。",
              {**identifiers, "action": {"enum": ["companies", "list", "get"], "type": "string"},
               "query": STRING, "offset": INTEGER, "limit": INTEGER}, ["action"])]
    if writable:
        tools.append((WRITE_TOOL, write,
                      "本人から保存を依頼された就活資料を企業データ置き場へ追加する。createで新規作成、appendはitem_idとexpected_versionで既存本文へ追記する。",
                      {**identifiers, "action": {"enum": ["create", "append"], "type": "string"},
                       "expected_version": INTEGER, "title": STRING, "category": STRING, "source_url": STRING,
                       "tags": {"type": "array", "items": STRING}, "body": STRING}, ["action", "company_id", "item_id", "body"]))

    def handler(operation):
        def run(args, **kwargs):
            try:
                result = operation(CompanyDataHub(store_factory()), args)
            except CareerError as error:
                result = {"error": error.code}
            except (OSError, sqlite3.Error):
                result = {"error": "company_data_unavailable"}
            return encoded(result) if serialize else result
        return run

    for name, operation, description, properties, required in tools:
        register(name=name, toolset="career", handler=handler(operation), schema={
            "name": name, "description": description,
            "parameters": {"type": "object", "properties": properties, "required": required, "additionalProperties": False}})


def register_company_data_skill(ctx):
    path = Path(__file__).resolve().parents[1] / "skills" / "company-data" / "SKILL.md"
    ctx.register_skill(name="company-data", path=path, description="企業ごとの資料・メモを検索、参照、保存する。")
