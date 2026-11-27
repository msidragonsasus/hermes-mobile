"""Private, shared Career workspace entries. SQLite remains the company directory."""
import hashlib
import json
import os
import re
import tempfile
import uuid
from contextlib import contextmanager
from pathlib import Path
from urllib.parse import urlsplit, urlunsplit

from .locking import job_lock
from .store import CareerError, encoded, now

ITEM_ID = re.compile(r"[a-f0-9]{32}")
BODY_LIMIT = 24000
FIELDS = {"title", "category", "tags", "source_url", "body"}


def invalid():
    return CareerError("invalid_company_data", "資料の入力内容を確認してください。")


def text(value, maximum, *, required=False):
    if not isinstance(value, str) or len(value) > maximum:
        raise invalid()
    if any((ord(char) < 32 and char not in "\t\n\r") or 0xD800 <= ord(char) <= 0xDFFF for char in value):
        raise invalid()
    value = value.strip()
    if required and not value:
        raise invalid()
    return value


def source_url(value, *, excerpt=False):
    value = text(value, 2048, required=excerpt)
    if not value:
        return ""
    try:
        parsed = urlsplit(value)
        parsed.port  # Validate an explicit port before persisting the locator.
        if (parsed.scheme not in ({"https"} if excerpt else {"http", "https"}) or not parsed.hostname
                or parsed.username is not None or parsed.password is not None
                or any(char.isspace() or char == "\\" for char in value)):
            raise ValueError
    except ValueError:
        raise invalid() from None
    return urlunsplit((parsed.scheme, parsed.netloc, parsed.path, "", "")) if excerpt else value


def fields(payload, *, excerpt=False):
    tags = payload.get("tags", [])
    if not isinstance(tags, list) or len(tags) > 12:
        raise invalid()
    return {"title": text(payload.get("title"), 160, required=True),
            "category": text(payload.get("category", ""), 60),
            "tags": list(dict.fromkeys(text(tag, 40, required=True) for tag in tags)),
            "source_url": source_url(payload.get("source_url", ""), excerpt=excerpt),
            "body": text(payload.get("body"), BODY_LIMIT, required=True)}


def page(rows, offset, limit, key):
    if type(offset) is not int or offset < 0 or type(limit) is not int or not 1 <= limit <= 50:
        raise invalid()
    end = offset + limit
    return {key: rows[offset:end], "total": len(rows), "next_offset": end if end < len(rows) else None}


class CompanyDataHub:
    def __init__(self, store, *, scoped_company_id=None):
        self.store = store
        self.root = store.directory.resolve() / "company-data"
        self.scoped_company_id = scoped_company_id

    def companies(self, query="", offset=0, limit=30):
        query = text(query, 200).casefold()
        with self.store.connect() as db:
            rows = [(row[0], json.loads(row[1])) for row in db.execute(
                "SELECT id,data FROM entities WHERE kind='companies' ORDER BY id")]
        companies = []
        for company_id, data in rows:
            if self.scoped_company_id and company_id != self.scoped_company_id:
                continue
            name = str(data.get("name") or data.get("title") or company_id)
            if not data.get("deleted_at") and (query in name.casefold() or query in company_id.casefold()):
                companies.append({"id": company_id, "name": name})
        return page(companies, offset, limit, "companies")

    @contextmanager
    def directory(self, company_id, *, create=False):
        text(company_id, 200, required=True)
        if self.scoped_company_id and company_id != self.scoped_company_id:
            raise CareerError("company_data_scope_conflict", "この相談に関連付けた企業のデータ置き場を指定してください。", 403)
        with self.store.connect() as db:
            company = self.store.entity(db, "companies", company_id)
        if not company or company["data"].get("deleted_at"):
            raise CareerError("company_missing", "企業が見つかりません。", 404)
        directory = self.root / hashlib.sha256(company_id.encode("utf-8")).hexdigest()
        lock = directory / ".lock"
        try:
            if any(path.is_symlink() or path.resolve() != path for path in (self.root, directory, lock)):
                raise OSError("Invalid workspace path")
            if create:
                self.root.mkdir(mode=0o700, exist_ok=True)
                directory.mkdir(mode=0o700, exist_ok=True)
            if not directory.exists():
                yield None
                return
            with job_lock(lock) as acquired:
                if not acquired:
                    raise CareerError("company_data_busy", "資料を更新中です。もう一度お試しください。", 409)
                yield directory
        except (OSError, ValueError):
            raise CareerError("company_data_unavailable", "資料の保存先を確認できません。", 503) from None

    @staticmethod
    def path(directory, item_id):
        if not isinstance(item_id, str) or not ITEM_ID.fullmatch(item_id):
            raise invalid()
        path = directory / (item_id + ".json")
        if path.is_symlink():
            raise OSError("Invalid item path")
        return path

    @staticmethod
    def read(path):
        if not path.exists():
            return None
        if not path.is_file() or path.stat().st_size > 160000:
            raise OSError("Invalid item file")
        row = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(row, dict):
            raise ValueError("Invalid item record")
        if not row.get("deleted_at") and (path.stem != row.get("id") or not FIELDS <= row.keys()):
            raise ValueError("Invalid item record")
        return row

    @staticmethod
    def write(path, row):
        descriptor, temporary = tempfile.mkstemp(prefix=".item-", dir=path.parent)
        try:
            with os.fdopen(descriptor, "wb") as stream:
                stream.write(encoded(row).encode("utf-8"))
                stream.flush()
                os.fsync(stream.fileno())
            os.replace(temporary, path)
            if os.name != "nt":
                directory_fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
                try:
                    os.fsync(directory_fd)
                finally:
                    os.close(directory_fd)
        finally:
            Path(temporary).unlink(missing_ok=True)

    @staticmethod
    def active(row):
        if not row or row.get("deleted_at"):
            raise CareerError("company_data_missing", "資料が見つかりません。", 404)
        return {key: value for key, value in row.items() if key != "create_fingerprint"}

    def list(self, company_id, query="", offset=0, limit=30):
        query = text(query, 200).casefold()
        rows = []
        with self.directory(company_id) as directory:
            for path in directory.glob("*.json") if directory else ():
                row = self.read(self.path(directory, path.stem))
                if not row or row.get("deleted_at"):
                    continue
                row = self.active(row)
                body = row.pop("body")
                if not any(query in value.casefold() for value in
                           (row["title"], row["category"], row["source_url"], *row["tags"], body)):
                    continue
                row["preview"] = " ".join(body.split())[:240]
                rows.append(row)
        rows.sort(key=lambda row: (row["updated_at"], row["id"]), reverse=True)
        return page(rows, offset, limit, "items")

    def get(self, company_id, item_id):
        with self.directory(company_id) as directory:
            return self.active(self.read(self.path(directory, item_id)) if directory else None)

    def create(self, company_id, payload, *, source="manual"):
        if not isinstance(payload, dict) or set(payload) - FIELDS - {"id"}:
            raise invalid()
        values = fields(payload, excerpt=source == "mypage")
        item_id = payload.get("id", uuid.uuid4().hex)
        if not isinstance(item_id, str) or not ITEM_ID.fullmatch(item_id):
            raise invalid()
        fingerprint = hashlib.sha256(encoded(dict(values, source=source)).encode("utf-8")).hexdigest()
        with self.directory(company_id, create=True) as directory:
            path = self.path(directory, item_id)
            previous = self.read(path)
            if previous:
                if previous.get("create_fingerprint") != fingerprint:
                    raise CareerError("company_data_id_conflict", "同じ資料IDが使用されています。", 409)
                return self.active(previous)
            stamp = now()
            row = dict(values, id=item_id, company_id=company_id, source=source,
                       version=1, created_at=stamp, updated_at=stamp, create_fingerprint=fingerprint)
            self.write(path, row)
            return self.active(row)

    def change(self, company_id, item_id, expected_version, *, payload=None, append=None):
        if type(expected_version) is not int or expected_version < 1:
            raise invalid()
        if payload is not None and (not isinstance(payload, dict) or set(payload) != FIELDS):
            raise invalid()
        with self.directory(company_id) as directory:
            path = self.path(directory, item_id) if directory else None
            row = self.read(path) if path else None
            deleting = payload is None and append is None
            if deleting and row and row.get("deleted_version") == expected_version:
                return {"deleted": True}
            self.active(row)
            if row["version"] != expected_version:
                raise CareerError("version_conflict", "別の画面やエージェントで更新されました。最新版を確認してください。", 409)
            if append is not None:
                row["body"] = text(row["body"] + "\n\n" + text(append, BODY_LIMIT, required=True), BODY_LIMIT, required=True)
            elif payload is not None:
                row.update(fields(payload, excerpt=row["source"] == "mypage"))
            else:
                self.write(path, {"deleted_at": now(), "deleted_version": expected_version})
                return {"deleted": True}
            row.update(version=expected_version + 1, updated_at=now())
            self.write(path, row)
            return self.active(row)
