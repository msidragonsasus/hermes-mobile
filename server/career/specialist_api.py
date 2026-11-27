"""Curated Career App tools for the specialist host's reviewed App grants."""
import os
import sqlite3
from pathlib import Path

from .career_core.agent_tools import register_career_tools
from .career_core.company_data_tools import register_company_data_tools
from .career_core.store import CareerError, Store

PROPOSAL_KINDS = frozenset({"companies", "company_links", "company_aliases", "company_statuses",
                            "applications", "tasks", "deadlines", "events"})


def shared_store(mode="ro"):
    directory = os.environ.get("CAREER_DATA_DIR")
    if not directory or not (Path(directory) / "career.sqlite3").is_file():
        raise CareerError("career_store_unavailable", "就活Appと同じ保存先を設定してください。", 503)
    return Store(directory, mode=mode)


def register_specialist_tools(register, *, access=None):
    if access not in (None, "read", "write"):
        raise ValueError("Invalid Career App grant")
    writable = access != "read"
    # The specialist host filters this catalog and dispatches by the reviewed App grant.
    def register_tool(*, name, schema, handler, toolset):
        def run(args, **kwargs):
            try:
                return handler(args, **kwargs)
            except CareerError as error:
                return {"error": error.code}
            except (OSError, sqlite3.Error):
                return {"error": "career_store_unavailable"}
        register(name, schema, run)

    register_career_tools(register_tool, shared_store, lambda: shared_store("rw"),
                          proposal_kinds=PROPOSAL_KINDS, writable=writable)
    register_company_data_tools(register_tool, shared_store, writable=writable, serialize=False)
