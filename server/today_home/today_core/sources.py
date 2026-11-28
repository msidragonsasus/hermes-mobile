"""Programmatic retrieval. Credentials never enter the plan or model context."""
import hashlib
import json
import os
import re
import sys
import time
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import quote, urljoin, urlsplit

from .store import PlanError

ASSIGNMENT = r"(?:course_[0-9]+_)?(?:report|query|drill|survey|project)_[0-9]+"


def mail_account(home, settings):
    email = settings["email"]
    if not email:
        raise PlanError("mail_not_configured", 409)
    plugin = str(Path(home) / "plugins" / "career")
    if Path(plugin).is_dir() and plugin not in sys.path:
        sys.path.insert(0, plugin)
    from career_core.google_accounts import GoogleAccounts
    accounts = [a for a in GoogleAccounts(home).accounts() if a["email"].lower() == email]
    if len(accounts) != 1 or accounts[0]["state"] != "connected":
        raise PlanError("mail_auth_required", 409)
    return accounts[0]["id"]


def search_mail(home, settings, query, maximum=20):
    identity = mail_account(home, settings)
    from career_core.google_connected_accounts import read_account
    try:
        result = read_account(home, dict(account_id=identity, action="search", query=query, max_results=maximum))["result"]
    except json.JSONDecodeError as error:
        # The installed Python formatter emits this exact non-JSON sentinel
        # for zero matches. Any other parsing failure remains a failed read.
        if error.doc.strip() != "No messages found.":
            raise
        result = []
    if isinstance(result, list):
        messages, more = result, False
    elif isinstance(result, dict) and ("messages" in result or result.get("resultSizeEstimate") == 0):
        messages, more = result.get("messages", []), bool(result.get("nextPageToken"))
    else:
        raise ValueError()
    if not isinstance(messages, list):
        raise ValueError()
    if not all(isinstance(message, dict) for message in messages):
        raise ValueError()
    # A successful query proves only the scope searched, never a full mailbox reconciliation.
    return dict(messages=messages[:maximum], query=query, scope="query", has_more=more or len(messages) >= maximum), "partial" if len(messages) >= maximum or more else "checked"


def read_mail(home, settings, message, *, full_text=False):
    identity = mail_account(home, settings)
    from career_core.google_connected_accounts import read_account
    full = read_account(home, dict(account_id=identity, action="get", message_id=message))["result"]
    text = json.dumps(full, ensure_ascii=False)
    title = full.get("subject", "メール") if isinstance(full, dict) else "メール"
    return dict(id=f"gmail:{identity}:{message}", source="gmail", title=str(title)[:150],
                url=f"https://mail.google.com/mail/u/?authuser={quote(settings['email'])}#all/{quote(message)}",
                text=text if full_text else text[:20000]), "partial" if len(text) > 20000 else "updated"


class _MailText(HTMLParser):
    def __init__(self):
        super().__init__()
        self.parts = []
        self.hidden = 0

    def handle_starttag(self, tag, attrs):
        if tag in {"style", "script", "head"}:
            self.hidden += 1
        if tag in {"br", "p", "div", "li", "tr"}:
            self.parts.append("\n")

    def handle_endtag(self, tag):
        if tag in {"style", "script", "head"} and self.hidden:
            self.hidden -= 1
        if tag in {"p", "div", "li", "tr"}:
            self.parts.append("\n")

    def handle_data(self, data):
        if not self.hidden:
            self.parts.append(data)


def _mail_fields(record):
    try:
        mail = json.loads(record.get("text", ""))
    except (ValueError, TypeError):
        mail = {}
    if not isinstance(mail, dict):
        mail = {}

    def field(*keys):
        for key in keys:
            value = mail.get(key)
            if isinstance(value, list):
                value = ", ".join(item for item in value if isinstance(item, str))
            if isinstance(value, (int, str)) and str(value).strip():
                return str(value).strip()
        return ""

    body = field("text_plain", "body", "text")
    html = field("html") if not body else ""
    if html or re.search(r"<(?:html|body|p|div|br|table)\b", body, re.I):
        parser = _MailText()
        parser.feed(html or body)
        parser.close()
        body = "\n".join(line.strip() for line in "".join(parser.parts).splitlines() if line.strip())
    return {"subject": field("subject"), "from": field("from", "sender"), "to": field("to"),
            "date": field("date", "internalDate"), "snippet": field("snippet"), "body": body}


def task_source_detail(home, store, identity):
    task, records, settings = store.task_sources(identity)
    proof = task.get("eligibility") or {}
    record = next(iter(records), {})
    detail = dict(task_id=identity, source=task["source"], title=record.get("title") or task.get("source_title", ""),
                  subject="", to="", date="", snippet="", body="", reason=task.get("reason", ""),
                  quote=proof.get("quote", ""), url=record.get("url") or task.get("url", ""),
                  checked_at=record.get("checked_at") or task.get("source_checked_at", ""))
    detail["from"] = ""
    if task["source"] != "gmail":
        detail["body"] = record.get("text", "")
        return detail

    fields = _mail_fields(record)
    if not fields["body"] or record.get("truncated") or len(record.get("text", "")) >= 20000:
        identity_parts = (record.get("id") or task.get("source_id", "")).split(":", 2)
        message_id = identity_parts[2] if len(identity_parts) == 3 and identity_parts[0] == "gmail" else ""
        if not message_id:
            link = urlsplit(detail["url"])
            if link.hostname == "mail.google.com":
                message_id = (link.fragment or link.path).rsplit("/", 1)[-1]
        if re.fullmatch("[a-fA-F0-9]{1,100}", message_id):
            try:
                live, _ = read_mail(home, settings, message_id, full_text=True)
                if len(identity_parts) < 3 or live["id"] == ":".join(identity_parts):
                    fields.update({key: value for key, value in _mail_fields(live).items() if value})
                    detail["checked_at"] = store.clock().isoformat()
            except Exception:
                pass  # Cached evidence remains available offline.
    detail.update(fields)
    detail["subject"] = fields["subject"] or detail["title"]
    return detail


def manaba_read_url(value, root):
    parsed, origin = urlsplit(value), urlsplit(root)
    name = parsed.path.rsplit("/", 1)[-1]
    return (parsed.scheme == "https" and parsed.netloc == origin.netloc and not parsed.query
            and not parsed.fragment and not parsed.username and (parsed.path == origin.path or
                bool(re.fullmatch(ASSIGNMENT + r"|home_library_(?:query|report|survey)", name))))


def verify_manaba_session(state_path, manaba_url):
    records, state = _read_manaba_list(state_path, manaba_url, verify_only=True)
    if state != "verified":
        raise PlanError("manaba_login_not_confirmed", 422)
    return records


def manaba(home, settings):
    url = settings["manaba_url"]
    if not url:
        return [], "not_configured"
    state = Path(home) / "today_home" / "manaba-session.json"
    if state.is_symlink() or not state.is_file():
        return [], "auth_required"
    if os.name != "nt" and state.stat().st_mode & 0o077:
        return [], "auth_required"
    return _read_manaba_list(state, url)


def _read_manaba_list(state, url, *, verify_only=False):
    from playwright.sync_api import sync_playwright
    def allowed(value):
        return manaba_read_url(value, url)

    # Start at the consolidated unsubmitted-assignment list, not a crawl of news.
    assignments = urljoin(url, "/ct/home_library_query")
    records, visited, queue, partial = [], set(), [assignments], False
    end = time.monotonic() + 120
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(headless=True, chromium_sandbox=True)
        try:
            context = browser.new_context(storage_state=str(state), java_script_enabled=False, accept_downloads=False,
                                          service_workers="block")
            # Read only the consolidated list. Opening a timed quiz itself can
            # start an attempt, so assignment/detail links are never followed.
            def read_list_only(route):
                if (route.request.method != "GET" or route.request.resource_type != "document"
                        or route.request.url != assignments):
                    return route.abort()
                # route.continue_ can follow redirects before another route handler runs.
                try:
                    response = route.fetch(max_redirects=0, timeout=20000)
                except Exception:
                    return route.fulfill(status=503, body="")
                if 300 <= response.status < 400:
                    return route.fulfill(status=403, body="")
                return route.fulfill(response=response)
            context.route("**/*", read_list_only)
            page = context.new_page()
            while queue and len(visited) < 20 and time.monotonic() < end:
                target = queue.pop(0)
                if target in visited:
                    continue
                visited.add(target)
                response = page.goto(target, wait_until="domcontentloaded", timeout=20000)
                if (not response or response.status >= 400 or not allowed(page.url)
                        or page.locator('input[type="password"]').count()):
                    return records, "partial" if records else "auth_required"
                text = page.locator("body").inner_text(timeout=5000)
                if not text.strip() or (not verify_only and "manaba" not in (page.title() + text).lower()):
                    return records, "partial" if records else "auth_required"
                if not re.search(r"未提出(?:の)?課題", text):
                    return [], "partial"
                if verify_only:
                    rows = page.locator("tr").evaluate_all(
                        "rows => rows.map(row => Array.from(row.querySelectorAll('a[href]'), a => a.href))")
                    count = sum(any(allowed(link) and re.fullmatch(ASSIGNMENT, urlsplit(link).path.rsplit("/", 1)[-1])
                                    for link in links) for links in rows)
                    return count, "verified"
                records.append(dict(id="manaba:list:" + hashlib.sha256(target.encode()).hexdigest()[:32], source="manaba",
                                    title="未提出課題一覧", url=target, text=text[:30000]))
                partial = partial or len(text) > 30000
                if "非表示に設定中" in text:
                    partial = True
                # Original rows retain course names, completion state and deadline text.
                rows = page.locator("tr").all_inner_texts()
                if not rows:
                    return records, "partial"
                partial = partial or len(rows) > 100 or any(len(row) > 6000 for row in rows)
                for index, content in enumerate(rows[:100]):
                    if not content.strip():
                        continue
                    links = page.locator("tr").nth(index).locator("a[href]").evaluate_all("nodes => nodes.map(n => ({url:n.href,title:n.textContent}))")
                    link = next((l for l in links if allowed(l["url"]) and re.fullmatch(
                        ASSIGNMENT, urlsplit(l["url"]).path.rsplit("/", 1)[-1])), None)
                    if link is None:
                        continue
                    locator, key = link["url"], link["url"]
                    records.append(dict(id="manaba:" + hashlib.sha256(key.encode()).hexdigest()[:32], source="manaba",
                                        title=(link["title"].strip() if link else "manaba")[:150], url=locator, text=content[:6000]))
                if len(records) == 1 and "該当する課題はありません" not in text:
                    partial = True
            return list({r["id"]: r for r in records}.values())[:200], "partial" if partial or queue or len(records) > 200 else "updated"
        finally:
            browser.close()


