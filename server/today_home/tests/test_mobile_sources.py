"""Profile-scoped mobile API tests using synthetic evidence and session state."""
import json
import os
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

from fastapi import FastAPI
from fastapi.testclient import TestClient

from today_core.api import create_router
from today_core.credentials import ManabaCredentialStore
from today_core import sources
from today_core.store import PlanError, PlanStore


class MobileSourceTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.home = Path(temp.name)
        self.store = PlanStore(self.home / "default")
        self.url = "https://learn.example.org/ct/home"
        self.settings = dict(email="reader@example.org", manaba_url=self.url, enabled=True)
        self.store.configure(self.settings)
        self.verify = Mock(return_value=0)
        self.auto_login = Mock()
        app = FastAPI()
        app.include_router(create_router(resolver=lambda name: (self.home / (name or "default"), name),
                                         manaba_verifier=self.verify,
                                         manaba_auto_login=self.auto_login))
        self.client = TestClient(app)
        admitted = patch("today_core.api.admitted_for_sensitive_route", return_value=True)
        self.auth = admitted.start()
        self.addCleanup(admitted.stop)

    def add_task(self, identity, source, source_id, eligibility=None):
        task = dict(id=identity, source=source, source_id=source_id, title="Task", reason="Evidence summary",
                    source_title="Original", url=self.url, source_checked_at="earlier", deadline=None, priority=1)
        if eligibility:
            task["eligibility"] = eligibility
        with self.store.db() as db:
            db.execute("INSERT INTO tasks(id,payload) VALUES(?,?)", (identity, json.dumps(task)))

    def cache(self, source, identity, text):
        record = dict(id=identity, source=source, title="Cached original", url=self.url, text=text)
        with self.store.db() as db:
            db.execute("INSERT INTO source_cache(id,source,payload,checked_at) VALUES(?,?,?,?)",
                       (identity, source, json.dumps(record), "checked"))

    def test_gmail_detail_and_profile_isolation(self):
        self.add_task("a", "gmail", "gmail:acct:abc", dict(quote="Exact quote", source_id="gmail:other"))
        self.cache("gmail", "gmail:acct:abc", json.dumps(dict(subject="Subject", sender="Sender", to=["A", "B"],
                   internalDate=123, snippet="Summary", html="<p>Hello &amp; bye</p><script>ignore()</script>")))
        with patch("today_core.sources.read_mail") as read:
            response = self.client.get("/tasks/a/source")
            self.assertEqual(200, response.status_code)
            self.assertEqual(dict(task_id="a", source="gmail", title="Cached original", subject="Subject",
                                  to="A, B", date="123", snippet="Summary", body="Hello & bye", reason="Evidence summary",
                                  quote="Exact quote", url=self.url, checked_at="checked",
                                  **{"from": "Sender"}), response.json())
            read.assert_not_called()
        self.assertEqual(404, self.client.get("/tasks/a/source?profile=other").status_code)
        self.assertEqual("task_missing", self.client.get("/tasks/absent/source").json()["detail"]["code"])
        self.auth.return_value = False
        self.assertEqual(401, self.client.get("/tasks/a/source").status_code)

    def test_gmail_live_fallback_and_offline_summary(self):
        self.add_task("a", "gmail", "gmail:acct:abc")
        self.cache("gmail", "gmail:acct:abc", '{"subject":"partially cached')
        record = dict(id="gmail:acct:abc", text=json.dumps(dict(body="Full body", subject="Full title")))
        with patch("today_core.sources.read_mail", return_value=(record, "updated")) as read:
            value = self.client.get("/tasks/a/source").json()
            self.assertEqual(("Full body", "Full title"), (value["body"], value["subject"]))
            self.assertEqual("abc", read.call_args.args[2])
        with patch("today_core.sources.read_mail", side_effect=RuntimeError()):
            value = self.client.get("/tasks/a/source").json()
            self.assertEqual(("Cached original", "Evidence summary", ""), (value["title"], value["reason"], value["body"]))

    def test_manaba_detail_uses_cached_eligibility_source_when_primary_missing(self):
        self.add_task("a", "manaba", "manaba:absent", dict(source_id="manaba:proof", quote="actual quote"))
        self.cache("manaba", "manaba:proof", "row text with actual quote")
        value = self.client.get("/tasks/a/source").json()
        self.assertEqual(("row text with actual quote", "actual quote", "checked"),
                         (value["body"], value["quote"], value["checked_at"]))
        self.assertTrue(all(isinstance(v, str) for v in value.values()))

    def test_interest_dismissal_projects_legacy_review_and_actionable(self):
        self.add_task("legacy", "gmail", "gmail:1")
        for kind in ("optional", "confirmed_obligation"):
            self.add_task(kind, "gmail", "gmail:2", dict(kind=kind, user_intent="confirmed", action_status="pending"))
        snapshot = self.client.get("/plan").json()
        self.assertEqual(["confirmed_obligation"], [t["id"] for t in snapshot["tasks"]])
        self.assertEqual({"optional", "legacy"}, {t["id"] for t in snapshot["review_tasks"]})
        for key in ("optional", "legacy", "confirmed_obligation"):
            value = self.client.put(f"/tasks/{key}/interest", json={"interested": False}).json()
            self.assertIn(key, {t["id"] for t in value["dismissed_tasks"]})
        persisted = self.client.get("/plan").json()
        self.assertEqual([], persisted["tasks"] + persisted["review_tasks"])
        self.assertEqual(3, len(persisted["dismissed_tasks"]))

    def test_session_verified_atomically_and_delete_is_scoped(self):
        with self.store.db() as db:
            db.execute("INSERT INTO state VALUES('coverage',?)", (json.dumps([dict(id="manaba", state="auth_required")]),))
        cookie = dict(name="session", value="synthetic", domain=".example.org", http_only=True, same_site="strict")
        payload = dict(url=self.url, cookies=[cookie])
        saved = self.store.root / "manaba-session.json"
        def verify(path, url):
            self.assertEqual(self.url, url)
            self.assertEqual(self.store.root, path.parent)
            if os.name != "nt":
                self.assertEqual(0o600, path.stat().st_mode & 0o777)
            state = json.loads(path.read_text())
            self.assertEqual([], state["origins"])
            self.assertEqual(("Strict", True), (state["cookies"][0]["sameSite"], state["cookies"][0]["httpOnly"]))
            return 0

        self.verify.side_effect = verify
        self.assertFalse(self.client.get("/manaba/status").json()["session_saved"])
        self.assertEqual(dict(ok=True, session_saved=True, assignment_count=0),
                         self.client.post("/manaba/session", json=payload).json())
        status = self.client.get("/manaba/status").json()
        self.assertTrue(status["session_saved"])
        self.assertEqual("checked", status["coverage_state"])
        original = saved.read_bytes()
        self.verify.side_effect = RuntimeError("synthetic failure")
        response = self.client.post("/manaba/session", json=payload)
        self.assertEqual(422, response.status_code)
        self.assertEqual("manaba_login_not_confirmed", response.json()["detail"]["code"])
        self.assertEqual(original, saved.read_bytes())
        self.assertFalse(list(self.store.root.glob(".manaba-*")))
        self.client.delete("/manaba/session?profile=other")
        self.assertTrue(saved.exists())
        self.assertEqual(dict(ok=True, session_saved=False), self.client.delete("/manaba/session").json())
        self.assertFalse(saved.exists())
        self.assertFalse(self.client.get("/manaba/status").json()["session_saved"])

    def test_reject_invalid_sessions_before_verifying_or_storing(self):
        cookie = dict(name="test", value="synthetic")
        for url, cookies in [(self.url, []), (self.url, [cookie] * 101), ("https://other.example/ct/home", [cookie]),
                             (self.url, [dict(cookie, domain="notlearn.example.org")]),
                             (self.url, [dict(cookie, same_site="invalid")]), (self.url, [dict(cookie, value="x" * 4097)])]:
            with self.subTest(url=url):
                response = self.client.post("/manaba/session", json=dict(url=url, cookies=cookies))
                self.assertEqual(422, response.status_code)
                self.assertNotIn("synthetic", response.text)
        self.assertEqual(409, self.client.post("/manaba/session?profile=other", json=dict(url=self.url, cookies=[cookie])).status_code)
        self.verify.assert_not_called()
        self.assertFalse(self.client.get("/manaba/status").json()["session_saved"])

    def test_manaba_list_httpx_reader_and_verifier(self):
        state = self.store.root / "manaba-session.json"
        state.write_text(json.dumps({
            "cookies": [
                {"name": "sessionid", "value": "live-val", "domain": "learn.example.org", "path": "/", "secure": True, "expires": -1},
                {"name": "stale", "value": "old", "domain": "learn.example.org", "path": "/", "secure": True, "expires": 1},
            ],
            "origins": [],
        }), encoding="utf-8")
        if os.name != "nt":
            os.chmod(state, 0o600)
        html = (
            "<html><head><title>manaba - home</title></head><body><h1>未提出の課題</h1>"
            "<table><tr><td>アンケート</td><td><a href='/ct/course_12_survey_34'>授業アンケート</a></td></tr>"
            "<tr><td>その他</td><td><a href='https://external.example/x'>外部</a></td></tr></table></body></html>"
        )
        ok_resp = Mock(status_code=200, text=html)
        with patch("today_core.sources.httpx.get", return_value=ok_resp) as getter:
            self.assertEqual(1, sources.verify_manaba_session(state, self.url))
            self.assertEqual("sessionid=live-val", getter.call_args.kwargs["headers"]["Cookie"])
            records, status = sources.manaba(self.home / "default", self.settings)
            self.assertEqual("updated", status)
            self.assertEqual(2, len(records))
            self.assertEqual("授業アンケート", records[1]["title"])

        with patch("today_core.sources.httpx.get", return_value=Mock(status_code=302, text="")):
            with self.assertRaises(PlanError) as ctx:
                sources.verify_manaba_session(state, self.url)
            self.assertEqual("manaba_login_not_confirmed", ctx.exception.code)
            self.assertEqual(([], "auth_required"), sources.manaba(self.home / "default", self.settings))

        with patch("today_core.sources.httpx.get", return_value=Mock(status_code=200, text="<html><body><input type='password'></body></html>")):
            self.assertEqual(([], "auth_required"), sources.manaba(self.home / "default", self.settings))

        with patch("today_core.sources.httpx.get", return_value=Mock(status_code=200, text="<html><title>manaba</title><body>ホーム</body></html>")):
            self.assertEqual(([], "partial"), sources.manaba(self.home / "default", self.settings))

        with patch("today_core.sources.httpx.get", side_effect=sources.httpx.ConnectError("offline")):
            with self.assertRaises(PlanError) as err:
                sources.verify_manaba_session(state, self.url)
            self.assertEqual((503, "manaba_verify_unavailable"), (err.exception.status, err.exception.code))
            self.assertEqual(([], "failed"), sources.manaba(self.home / "default", self.settings))

    def test_manaba_credentials_auto_login_and_url_change_cleanup(self):
        from cryptography.fernet import Fernet
        key_dir = self.home / "creds"
        key_dir.mkdir()
        key_file = key_dir / "career-key"
        key_file.write_bytes(Fernet.generate_key())
        if os.name != "nt":
            os.chmod(key_file, 0o600)

        with patch.dict(os.environ, {"CREDENTIALS_DIRECTORY": str(key_dir)}):
            def make_temp(url, login_id, password, target_dir):
                self.assertEqual(self.url, url)
                fd, fname = tempfile.mkstemp(dir=target_dir, prefix=".manaba-", suffix=".json")
                with os.fdopen(fd, "w", encoding="utf-8") as f:
                    json.dump({"cookies": [{"name": "sessionid", "value": "auto", "domain": "learn.example.org", "path": "/", "secure": True}], "origins": []}, f)
                return Path(fname), 3

            self.auto_login.side_effect = make_temp
            self.assertEqual(409, self.client.post("/manaba/login").status_code)

            resp = self.client.post("/manaba/credentials", json={"login_id": " s1234 ", "password": "secret-pw"})
            self.assertEqual(200, resp.status_code)
            self.assertEqual(dict(ok=True, session_saved=True, credentials_saved=True, assignment_count=3), resp.json())

            status = self.client.get("/manaba/status").json()
            self.assertTrue(status["session_saved"])
            self.assertTrue(status["credentials_saved"])

            cred_file = self.store.root / "manaba-credentials.sealed"
            self.assertTrue(cred_file.is_file())
            self.assertNotIn(b"secret-pw", cred_file.read_bytes())

            # Expired session triggers automatic re-login inside sources.manaba().
            state_file = self.store.root / "manaba-session.json"
            state_file.write_text('{"cookies":[{"name":"sessionid","value":"old","domain":"learn.example.org","path":"/","secure":true}],"origins":[]}', encoding="utf-8")
            if os.name != "nt":
                os.chmod(state_file, 0o600)
            responses = [
                Mock(status_code=302, text=""),
                Mock(status_code=200, text="<html><title>manaba</title><body>未提出の課題<table><tr><th>課題</th></tr></table>該当する課題はありません</body></html>"),
            ]
            with patch("today_core.sources.httpx.get", side_effect=responses), patch("today_core.sources.login_manaba_with_credentials", side_effect=make_temp) as relogin:
                records, st = sources.manaba(self.home / "default", self.settings)
                self.assertEqual("updated", st)
                self.assertEqual(1, len(records))
                self.assertEqual(("s1234", "secret-pw"), relogin.call_args.args[1:3])

            # Failed auto-login does not save broken credentials or leak passwords.
            self.auto_login.side_effect = PlanError("manaba_auto_login_failed", 422)
            bad = self.client.post("/manaba/credentials", json={"login_id": "bad", "password": "wrong-pw"})
            self.assertEqual(422, bad.status_code)
            self.assertNotIn("wrong-pw", bad.text)
            self.assertEqual("s1234", ManabaCredentialStore(self.home / "default").read()["login_id"])

            # Explicit saved-credential login reuses stored encrypted credentials.
            self.auto_login.side_effect = make_temp
            reauth = self.client.post("/manaba/login")
            self.assertEqual(200, reauth.status_code)
            self.assertEqual(dict(ok=True, session_saved=True, credentials_saved=True, assignment_count=3), reauth.json())

            # Delete removes stored credentials cleanly.
            self.assertEqual(dict(ok=True, credentials_saved=False), self.client.delete("/manaba/credentials").json())
            self.assertFalse(self.client.get("/manaba/status").json()["credentials_saved"])

            # Changing manaba URL clears any remaining credential file.
            ManabaCredentialStore(self.home / "default").write(self.url, "s1234", "pw2")
            self.store.configure(dict(email="reader@example.org", manaba_url="https://other.example/ct/home", enabled=True))
            self.assertFalse(cred_file.exists())
