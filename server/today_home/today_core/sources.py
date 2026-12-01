"""Programmatic retrieval. Credentials never enter the plan or model context."""
import hashlib
import json
import logging
import threading
import os
import re
import sys
import tempfile
import time
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import quote, urljoin, urlsplit

import httpx

from .credentials import ManabaCredentialStore
from .store import PlanError, PlanStore

ASSIGNMENT = r"(?:course_[0-9]+_)?(?:report|query|drill|survey|project)_[0-9]+"
logger = logging.getLogger(__name__)
MANABA_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"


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


class _ManabaListParser(HTMLParser):
    def __init__(self, base_url):
        super().__init__(convert_charrefs=True)
        self.base_url = base_url
        self.hidden = 0
        self.in_title = False
        self.in_body = False
        self.has_password_input = False
        self.title_parts = []
        self.body_parts = []
        self.rows = []
        self._row_parts = None
        self._row_links = None
        self._link = None
        self._link_parts = None

    def handle_starttag(self, tag, attrs):
        attr_map = {k.lower(): (v or "") for k, v in attrs}
        t = tag.lower()
        if t == "title":
            self.in_title = True
        elif t == "body":
            self.in_body = True
        elif t in {"script", "style", "noscript"}:
            self.hidden += 1
        elif t == "input" and attr_map.get("type", "text").strip().lower() == "password":
            self.has_password_input = True

        if self.hidden:
            return
        if t == "tr":
            if self._row_parts is not None:
                self._flush_row()
            self._row_parts = []
            self._row_links = []
            if self.in_body:
                self.body_parts.append("\n")
        elif t in {"td", "th", "br", "p", "div", "li"}:
            if self.in_body:
                self.body_parts.append("\n" if t in {"br", "p", "div", "li"} else " ")
            if self._row_parts is not None:
                self._row_parts.append("\n" if t == "br" else " ")
        elif t == "a" and self._row_links is not None and "href" in attr_map:
            self._link = urljoin(self.base_url, attr_map["href"].strip())
            self._link_parts = []

    def handle_endtag(self, tag):
        t = tag.lower()
        if t == "title":
            self.in_title = False
        elif t == "body":
            self.in_body = False
        elif t in {"script", "style", "noscript"} and self.hidden:
            self.hidden -= 1
        elif t == "a" and self._link is not None:
            link_text = re.sub(r"\s+", " ", "".join(self._link_parts or [])).strip()
            self._row_links.append({"url": self._link, "title": link_text})
            self._link = None
            self._link_parts = None
        elif t == "tr" and self._row_parts is not None:
            self._flush_row()
            if self.in_body:
                self.body_parts.append("\n")
        elif t in {"td", "th", "p", "div", "li"}:
            if self.in_body:
                self.body_parts.append("\n" if t in {"p", "div", "li"} else " ")
            if self._row_parts is not None:
                self._row_parts.append(" ")

    def handle_data(self, data):
        if self.in_title:
            self.title_parts.append(data)
        if self.hidden:
            return
        if self.in_body:
            self.body_parts.append(data)
        if self._row_parts is not None:
            self._row_parts.append(data)
        if self._link_parts is not None:
            self._link_parts.append(data)

    def _flush_row(self):
        text = re.sub(r"[ \t\xa0]+", " ", "".join(self._row_parts or [])).strip()
        text = re.sub(r"\s*\n\s*", "\n", text).strip()
        self.rows.append((text, list(self._row_links or [])))
        self._row_parts = None
        self._row_links = None

    def body_text(self):
        lines = []
        for raw in "".join(self.body_parts).splitlines():
            clean = re.sub(r"[ \t\xa0]+", " ", raw).strip()
            if clean:
                lines.append(clean)
        return "\n".join(lines)

    @property
    def title(self):
        return "".join(self.title_parts).strip()


def _cookies_for_url(state_path, target_url):
    data = json.loads(Path(state_path).read_text(encoding="utf-8"))
    parsed = urlsplit(target_url)
    host = (parsed.hostname or "").lower()
    req_path = parsed.path or "/"
    now = time.time()
    pairs = []
    for cookie in data.get("cookies", []):
        if not isinstance(cookie, dict):
            continue
        name, value = cookie.get("name"), cookie.get("value")
        if not isinstance(name, str) or not isinstance(value, str) or not name:
            continue
        if any(ord(c) < 32 for c in name + value):
            continue
        domain = (cookie.get("domain") or "").lower().lstrip(".")
        if not domain or not (host == domain or host.endswith("." + domain)):
            continue
        cpath = cookie.get("path") or "/"
        prefix = cpath if cpath.endswith("/") else cpath + "/"
        if req_path != cpath and not req_path.startswith(prefix):
            continue
        if cookie.get("secure") and parsed.scheme != "https":
            continue
        expires = cookie.get("expires")
        if isinstance(expires, (int, float)) and not isinstance(expires, bool) and expires > 0 and expires < now:
            continue
        pairs.append((name, value))
    return pairs


def _find_chromium_executable(playwright):
    default_path = getattr(playwright.chromium, "executable_path", None)
    if default_path and Path(default_path).is_file():
        return None
    roots = []
    for raw in (
        Path(os.environ.get("HOME", "").strip()) / ".cache" / "ms-playwright"
        if os.environ.get("HOME", "").strip()
        else None,
        Path(os.environ.get("PLAYWRIGHT_BROWSERS_PATH", "").strip())
        if os.environ.get("PLAYWRIGHT_BROWSERS_PATH", "").strip()
        else None,
        Path("/var/lib/hermes/.cache/ms-playwright"),
    ):
        if raw and raw.is_dir() and raw not in roots:
            roots.append(raw)

    def _rev(path):
        m = re.search(r"-(\d+)$", path.parent.parent.name)
        return int(m.group(1)) if m else 0

    for root in roots:
        for pattern in (
            "chromium_headless_shell-*/chrome-headless-shell-linux64/chrome-headless-shell",
            "chromium-*/chrome-linux64/chrome",
        ):
            matches = sorted((p for p in root.glob(pattern) if p.is_file()), key=_rev, reverse=True)
            if matches:
                return str(matches[0])
    agent_browser = os.environ.get("AGENT_BROWSER_EXECUTABLE_PATH", "").strip()
    if agent_browser and Path(agent_browser).is_file():
        return agent_browser
    return None


def verify_manaba_session(state_path, manaba_url):
    records, state = _read_manaba_list(state_path, manaba_url, verify_only=True)
    if state != "verified":
        raise PlanError("manaba_login_not_confirmed", 422)
    return records


def _is_valid_private_file(path):
    return not path.is_symlink() and path.is_file() and (os.name == "nt" or not (path.stat().st_mode & 0o077))


def login_manaba_with_credentials(manaba_url, login_id, password, target_dir, *, verifier=verify_manaba_session):
    """Sign into Hitotsubashi SSO / manaba in headless Chromium and persist only scoped cookies cleanly."""
    try:
        from playwright.sync_api import sync_playwright
    except ImportError:
        raise PlanError("manaba_browser_unavailable", 503) from None

    origin = urlsplit(manaba_url)
    host = (origin.hostname or "").lower()
    target_dir = Path(target_dir)
    if target_dir.is_symlink():
        raise PlanError("storage_unavailable", 503)
    target_dir.mkdir(mode=0o700, parents=True, exist_ok=True)

    with sync_playwright() as playwright:
        exe = _find_chromium_executable(playwright)
        launch_kwargs = {"headless": True, "chromium_sandbox": True}
        if exe:
            launch_kwargs["executable_path"] = exe
        try:
            browser = playwright.chromium.launch(**launch_kwargs)
        except Exception:
            raise PlanError("manaba_browser_unavailable", 503) from None
        try:
            context = browser.new_context(
                accept_downloads=False,
                service_workers="block",
                locale="ja-JP",
            )

            def https_only(route):
                if urlsplit(route.request.url).scheme in {"https", "about", "data", "blob"}:
                    return route.continue_()
                return route.abort()

            context.route("**/*", https_only)
            page = context.new_page()
            try:
                page.goto(manaba_url, wait_until="domcontentloaded", timeout=20000)
            except Exception:
                raise PlanError("manaba_browser_unavailable", 503) from None

            # Wait for either an already signed-in manaba page or the SSO password form (OpenAM XUI renders asynchronously).
            deadline = time.monotonic() + 15.0
            while time.monotonic() < deadline:
                cur = urlsplit(page.url)
                if cur.scheme == "https" and cur.netloc == origin.netloc and cur.path.startswith("/ct/") and page.locator('input[type="password"]:visible').count() == 0:
                    break
                if page.locator('input[type="password"]:visible').count() > 0:
                    break
                page.wait_for_timeout(250)

            cur = urlsplit(page.url)
            if cur.scheme != "https":
                raise PlanError("manaba_auto_login_failed", 422)

            if page.locator('input[type="password"]:visible').count() > 0:
                user_loc = page.locator(
                    '#idToken1, input[name="callback_0"], input[autocomplete*="username"], '
                    'input[type="text"]:visible, input[type="email"]:visible'
                ).first
                pass_loc = page.locator('#idToken2, input[name="callback_1"], input[type="password"]:visible').first
                if user_loc.count() == 0 or pass_loc.count() == 0:
                    raise PlanError("manaba_auto_login_failed", 422)
                user_loc.fill(login_id)
                pass_loc.fill(password)
                submit_loc = page.locator('#loginButton_0, input[type="submit"]:visible, button[type="submit"]:visible').first
                if submit_loc.count() > 0:
                    submit_loc.click()
                else:
                    pass_loc.press("Enter")

                post_deadline = time.monotonic() + 25.0
                while time.monotonic() < post_deadline:
                    page.wait_for_timeout(300)
                    cur = urlsplit(page.url)
                    if cur.scheme == "https" and cur.netloc == origin.netloc and cur.path.startswith("/ct/") and page.locator('input[type="password"]').count() == 0:
                        try:
                            page.wait_for_load_state("domcontentloaded", timeout=10000)
                        except Exception:
                            pass
                        break
                    if page.locator('input[autocomplete="one-time-code"]:visible').count() > 0:
                        raise PlanError("manaba_mfa_required", 422)
                    try:
                        body_snippet = page.locator("body").inner_text(timeout=1000)
                    except Exception:
                        body_snippet = ""
                    if any(token in body_snippet for token in ("ワンタイム", "認証コード", "二要素", "多要素", "2段階")):
                        raise PlanError("manaba_mfa_required", 422)
                else:
                    raise PlanError("manaba_auto_login_failed", 422)
            elif not (cur.scheme == "https" and cur.netloc == origin.netloc and cur.path.startswith("/ct/")):
                raise PlanError("manaba_auto_login_failed", 422)

            scoped_cookies = [
                cookie
                for cookie in context.storage_state().get("cookies", [])
                if (cookie.get("domain") or "").lower().lstrip(".") == host
            ]
            if not scoped_cookies:
                raise PlanError("manaba_auto_login_failed", 422)

            fd, filename = tempfile.mkstemp(dir=target_dir, prefix=".manaba-", suffix=".json")
            temp_path = Path(filename)
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as stream:
                    json.dump({"cookies": scoped_cookies, "origins": []}, stream)
                count = verifier(temp_path, manaba_url)
                if type(count) is not int or count < 0:
                    raise ValueError()
                return temp_path, count
            except Exception:
                temp_path.unlink(missing_ok=True)
                raise
        finally:
            browser.close()


# One sign-in at a time: a run and the app may both notice an expired session.
_MANABA_LOGIN_LOCK = threading.Lock()
_MANABA_RETRY_CODES = {"manaba_browser_unavailable", "manaba_verify_unavailable"}


def manaba(home, settings, *, login_helper=None):
    url = settings["manaba_url"]
    if not url:
        return [], "not_configured"
    home_path = Path(home)
    state = home_path / "today_home" / "manaba-session.json"
    if _is_valid_private_file(state):
        records, status = _read_manaba_list(state, url)
        if status != "auth_required":
            return records, status

    cred_store = ManabaCredentialStore(home_path)
    if not cred_store.has_credentials():
        return [], "auth_required"

    waited = not _MANABA_LOGIN_LOCK.acquire(blocking=False)
    if waited:
        _MANABA_LOGIN_LOCK.acquire()
    try:
        # Another thread renewed the session while this one waited.
        if waited and _is_valid_private_file(state):
            records, status = _read_manaba_list(state, url)
            if status != "auth_required":
                return records, status
        temp_path = None
        try:
            saved = cred_store.read()
            if saved.get("manaba_url") != url:
                return [], "auth_required"
            login = login_helper or login_manaba_with_credentials
            for attempt in range(2):
                try:
                    temp_path, _ = login(url, saved["login_id"], saved["password"], home_path / "today_home")
                    break
                except PlanError as error:
                    if attempt or error.code not in _MANABA_RETRY_CODES:
                        raise
            PlanStore(home_path).update_manaba_session(temp_path, url)
            temp_path = None
            if _is_valid_private_file(state):
                return _read_manaba_list(state, url)
            return [], "auth_required"
        except Exception as error:
            # The reason only; never the ID, password, cookies or page.
            logger.warning("manaba auto login failed: %s", getattr(error, "code", type(error).__name__))
            return [], "auth_required"
        finally:
            if temp_path is not None:
                Path(temp_path).unlink(missing_ok=True)
    finally:
        _MANABA_LOGIN_LOCK.release()


def _read_manaba_list(state, url, *, verify_only=False):
    def allowed(value):
        return manaba_read_url(value, url)

    # Start at the consolidated unsubmitted-assignment list, not a crawl of news.
    assignments = urljoin(url, "/ct/home_library_query")
    try:
        pairs = _cookies_for_url(state, assignments)
    except Exception:
        return [], "auth_required"
    if not pairs:
        return [], "auth_required"

    headers = {
        "User-Agent": MANABA_USER_AGENT,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "ja,en;q=0.8",
        "Cookie": "; ".join(f"{name}={value}" for name, value in pairs),
    }
    try:
        response = httpx.get(assignments, headers=headers, follow_redirects=False, timeout=20.0)
    except httpx.HTTPError:
        if verify_only:
            raise PlanError("manaba_verify_unavailable", 503) from None
        return [], "failed"

    if 300 <= response.status_code < 400 or response.status_code >= 400:
        return [], "auth_required"

    parser = _ManabaListParser(assignments)
    parser.feed(response.text)
    parser.close()
    text = parser.body_text()
    if (
        parser.has_password_input
        or not text.strip()
        or (not verify_only and "manaba" not in (parser.title + text).lower())
    ):
        return [], "auth_required"
    if not re.search(r"未提出(?:の)?課題", text):
        return [], "partial"
    if verify_only:
        count = sum(
            any(
                allowed(link["url"]) and re.fullmatch(ASSIGNMENT, urlsplit(link["url"]).path.rsplit("/", 1)[-1])
                for link in links
            )
            for _, links in parser.rows
        )
        return count, "verified"

    records = [
        dict(
            id="manaba:list:" + hashlib.sha256(assignments.encode()).hexdigest()[:32],
            source="manaba",
            title="未提出課題一覧",
            url=assignments,
            text=text[:30000],
        )
    ]
    partial = len(text) > 30000 or ("非表示に設定中" in text)
    if not parser.rows:
        return records, "partial"
    partial = partial or len(parser.rows) > 100 or any(len(content) > 6000 for content, _ in parser.rows)
    for content, links in parser.rows[:100]:
        if not content.strip():
            continue
        link = next(
            (
                item
                for item in links
                if allowed(item["url"]) and re.fullmatch(ASSIGNMENT, urlsplit(item["url"]).path.rsplit("/", 1)[-1])
            ),
            None,
        )
        if link is None:
            continue
        locator = link["url"]
        records.append(
            dict(
                id="manaba:" + hashlib.sha256(locator.encode()).hexdigest()[:32],
                source="manaba",
                title=(link["title"].strip() or "manaba")[:150],
                url=locator,
                text=content[:6000],
            )
        )
    if len(records) == 1 and "該当する課題はありません" not in text:
        partial = True
    return list({r["id"]: r for r in records}.values())[:200], "partial" if partial or len(records) > 200 else "updated"


