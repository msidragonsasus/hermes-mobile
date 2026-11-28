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
from today_core.store import PlanStore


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
        app = FastAPI()
        app.include_router(create_router(resolver=lambda name: (self.home / (name or "default"), name),
                                         manaba_verifier=self.verify))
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
