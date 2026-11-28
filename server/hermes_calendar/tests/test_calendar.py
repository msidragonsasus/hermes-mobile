import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

from fastapi import FastAPI
from fastapi.testclient import TestClient

from calendar_core import api as calendar_api
from calendar_core.agent_tools import CalendarTools
from calendar_store import CalendarError, CalendarStore

PLUGIN_ROOT = Path(__file__).resolve().parents[1]
CLI_PATH = PLUGIN_ROOT / "calendar_store.py"


class CalendarStoreTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = Path(self.tmp.name) / "calendar" / "personal.sqlite3"
        self.store = CalendarStore(db_path=self.db_path)

    def tearDown(self):
        self.tmp.cleanup()

    def test_cross_month_shift_listed_in_both_months_and_accounted_in_start_month(self):
        added = self.store.add(
            "check-night",
            "shift",
            "夜勤テスト",
            "2026-11-30T22:00",
            "2026-12-01T05:00",
            break_minutes=60,
            hourly_yen=1200,
        )
        self.assertEqual(360, added["paid_minutes"])
        self.assertEqual(7200, added["estimated_yen"])

        # Idempotent retry with identical payload succeeds and keeps 1 row.
        retried = self.store.add(
            "check-night",
            "shift",
            "夜勤テスト",
            "2026-11-30T22:00",
            "2026-12-01T05:00",
            break_minutes=60,
            hourly_yen=1200,
        )
        self.assertEqual(added, retried)

        # Conflicting payload on same ID raises 409 conflict.
        with self.assertRaises(CalendarError) as ctx:
            self.store.add(
                "check-night",
                "shift",
                "別件名",
                "2026-11-30T22:00",
                "2026-12-01T05:00",
                break_minutes=60,
                hourly_yen=1200,
            )
        self.assertEqual("id_conflict", ctx.exception.code)
        self.assertEqual(409, ctx.exception.status)

        # Add an unpriced shift in Dec and a personal event in Dec.
        self.store.add("dec-shift", "shift", "日勤", "2026-12-05T09:00", "2026-12-05T14:00", break_minutes=30)
        self.store.add("dec-event", "event", "歯医者", "2026-12-05T16:00", "2026-12-05T17:00")

        nov = self.store.month_payload("2026-11")
        self.assertEqual(1, len(nov["entries"]))
        self.assertEqual(
            {
                "accounting_rule": "start_date",
                "shift_count": 1,
                "paid_minutes": 360,
                "estimated_yen": 7200,
                "unpriced_shift_count": 0,
                "carry_in_shift_count": 0,
                "event_count": 0,
            },
            nov["summary"],
        )

        dec = self.store.month_payload("2026-12")
        self.assertEqual(["check-night", "dec-shift", "dec-event"], [e["id"] for e in dec["entries"]])
        self.assertEqual(
            {
                "accounting_rule": "start_date",
                "shift_count": 1,
                "paid_minutes": 270,
                "estimated_yen": 0,
                "unpriced_shift_count": 1,
                "carry_in_shift_count": 1,
                "event_count": 1,
            },
            dec["summary"],
        )

    def test_validation_rejects_invalid_entries(self):
        with self.assertRaises(CalendarError) as ctx:
            self.store.add("e1", "event", "予定", "2026-11-28T10:00", "2026-11-28T11:00", break_minutes=10)
        self.assertEqual("shift_only_fields", ctx.exception.code)

        with self.assertRaises(CalendarError) as ctx:
            self.store.add("e2", "event", "予定", "2026-11-28T10:00", "2026-11-28T11:00", hourly_yen=1000)
        self.assertEqual("shift_only_fields", ctx.exception.code)

        with self.assertRaises(CalendarError) as ctx:
            self.store.add("s1", "shift", "逆転", "2026-11-28T12:00", "2026-11-28T10:00")
        self.assertEqual("invalid_range", ctx.exception.code)

        with self.assertRaises(CalendarError) as ctx:
            self.store.add("s2", "shift", "休憩過多", "2026-11-28T10:00", "2026-11-28T11:00", break_minutes=61)
        self.assertEqual("invalid_shift_values", ctx.exception.code)

        with self.assertRaises(CalendarError) as ctx:
            self.store.edit("missing", "event", "予定", "2026-11-28T10:00", "2026-11-28T11:00")
        self.assertEqual(404, ctx.exception.status)


class CalendarCliTests(unittest.TestCase):
    def test_migration_doc_cli_smoke_sequence(self):
        with tempfile.TemporaryDirectory() as directory:
            env = os.environ.copy()
            env["HERMES_CALENDAR_DB"] = str(Path(directory) / "cli-test.sqlite3")
            env["PYTHONIOENCODING"] = "utf-8"

            def run_cli(*args):
                return subprocess.run(
                    [sys.executable, str(CLI_PATH), *args],
                    capture_output=True,
                    text=True,
                    encoding="utf-8",
                    env=env,
                    check=True,
                )

            run_cli(
                "add",
                "check-night",
                "shift",
                "移行テスト",
                "2026-11-30T22:00",
                "2026-12-01T05:00",
                "--break-minutes",
                "60",
                "--hourly-yen",
                "1200",
            )
            dec_json = json.loads(run_cli("month", "2026-12").stdout)
            self.assertEqual(1, len(dec_json))
            self.assertEqual("check-night", dec_json[0]["id"])
            self.assertEqual(360, dec_json[0]["paid_minutes"])
            self.assertEqual(7200, dec_json[0]["estimated_yen"])

            html = run_cli("month", "2026-12", "--html").stdout
            self.assertIn("2026年12月", html)
            self.assertIn("勤務 継続 移行テスト", html)

            deleted = json.loads(run_cli("delete", "check-night").stdout)
            self.assertEqual({"id": "check-night", "deleted": True}, deleted)
            self.assertEqual([], json.loads(run_cli("month", "2026-12").stdout))


class CalendarApiAndToolsTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.homes = {
            "default": Path(self.tmp.name) / "default",
            "other": Path(self.tmp.name) / "other",
        }
        self.env_patch = mock.patch.dict(os.environ, {}, clear=False)
        self.env_patch.start()
        os.environ.pop("HERMES_CALENDAR_DB", None)

        def resolver(profile):
            target = profile or "default"
            if target not in self.homes:
                raise CalendarError("profile_missing", "missing", 404)
            return self.homes[target], target

        self.app = FastAPI()
        self.app.include_router(calendar_api.create_router(resolver=resolver), prefix="/api/plugins/hermes_calendar")
        self.client = TestClient(self.app)

    def tearDown(self):
        self.env_patch.stop()
        self.tmp.cleanup()

    def test_auth_guard_cross_origin_and_missing_guard_fail_closed(self):
        with mock.patch.object(calendar_api, "admitted_for_sensitive_route", None):
            self.assertEqual(503, self.client.get("/api/plugins/hermes_calendar/month?month=2026-11").status_code)

        with mock.patch.object(calendar_api, "admitted_for_sensitive_route", return_value=False):
            self.assertEqual(401, self.client.get("/api/plugins/hermes_calendar/month?month=2026-11").status_code)

        with mock.patch.object(calendar_api, "admitted_for_sensitive_route", return_value=True):
            res = self.client.post(
                "/api/plugins/hermes_calendar/entries",
                headers={"origin": "https://evil.example"},
                json={
                    "kind": "event",
                    "title": "blocked",
                    "start": "2026-11-28T10:00",
                    "end": "2026-11-28T11:00",
                },
            )
            self.assertEqual(403, res.status_code)

    def test_agent_tools_and_mobile_api_share_db_and_isolate_profiles(self):
        agent = CalendarTools(home=self.homes["default"])
        added = agent.call(
            "calendar_add",
            {
                "id": "night-1",
                "kind": "shift",
                "title": "コンビニ夜勤",
                "start": "2026-11-30T22:00",
                "end": "2026-12-01T05:00",
                "break_minutes": 60,
                "hourly_yen": 1200,
            },
        )
        self.assertEqual("night-1", added["entry"]["id"])

        with mock.patch.object(calendar_api, "admitted_for_sensitive_route", return_value=True):
            # Mobile reads Dec and sees the night shift added by Hermes.
            dec = self.client.get("/api/plugins/hermes_calendar/month?month=2026-12&profile=default")
            self.assertEqual(200, dec.status_code)
            body = dec.json()
            self.assertEqual(1, len(body["entries"]))
            self.assertEqual("night-1", body["entries"][0]["id"])
            self.assertEqual(0, body["summary"]["estimated_yen"])
            self.assertEqual(1, body["summary"]["carry_in_shift_count"])

            # Another profile is isolated.
            other = self.client.get("/api/plugins/hermes_calendar/month?month=2026-12&profile=other")
            self.assertEqual(200, other.status_code)
            self.assertEqual([], other.json()["entries"])

            # Mobile edits end time and break minutes.
            edited = self.client.put(
                "/api/plugins/hermes_calendar/entries/night-1?profile=default",
                json={
                    "kind": "shift",
                    "title": "コンビニ夜勤",
                    "start": "2026-11-30T22:00",
                    "end": "2026-12-01T06:00",
                    "break_minutes": 45,
                    "hourly_yen": 1200,
                },
            )
            self.assertEqual(200, edited.status_code)
            self.assertEqual(435, edited.json()["entry"]["paid_minutes"])
            self.assertEqual(8700, edited.json()["entry"]["estimated_yen"])

            # Hermes agent reads back the updated shift.
            nov = agent.call("calendar_month", {"month": "2026-11"})
            self.assertEqual(435, nov["entries"][0]["paid_minutes"])
            self.assertEqual(8700, nov["summary"]["estimated_yen"])

            # Mobile deletes entry.
            deleted = self.client.delete("/api/plugins/hermes_calendar/entries/night-1?profile=default")
            self.assertEqual(200, deleted.status_code)
            self.assertEqual({"id": "night-1", "deleted": True}, deleted.json())
            self.assertEqual([], agent.call("calendar_month", {"month": "2026-12"})["entries"])


if __name__ == "__main__":
    unittest.main()
