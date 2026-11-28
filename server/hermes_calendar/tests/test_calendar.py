import json
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest
from contextlib import closing
from datetime import datetime, timedelta, timezone
from pathlib import Path
from unittest import mock

from fastapi import FastAPI
from fastapi.testclient import TestClient

from calendar_core import api as calendar_api
from calendar_core.agent_tools import CalendarTools
from calendar_core.deadline_sync import sync_deadlines_to_store
from calendar_core.google_calendar_sync import (
    fetch_events as fetch_google_events,
    invalidate_cache as invalidate_google_cache,
    push_entry as push_google_entry,
)
from calendar_core.today_hub import build_today_hub
from calendar_store import (
    CalendarError,
    CalendarStore,
    compute_payday_date,
    count_night_minutes,
    cutoff_period_bounds,
    is_jp_holiday,
    resolve_default_break_minutes,
)

PLUGIN_ROOT = Path(__file__).resolve().parents[1]
CLI_PATH = PLUGIN_ROOT / "calendar_store.py"
JST = timezone(timedelta(hours=9))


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
        self.assertEqual("start_date", nov["summary"]["accounting_rule"])
        self.assertEqual(1, nov["summary"]["shift_count"])
        self.assertEqual(360, nov["summary"]["paid_minutes"])
        self.assertEqual(7200, nov["summary"]["estimated_yen"])
        self.assertEqual(0, nov["summary"]["carry_in_shift_count"])

        dec = self.store.month_payload("2026-12")
        self.assertEqual(["check-night", "dec-shift", "dec-event"], [e["id"] for e in dec["entries"]])
        self.assertEqual(1, dec["summary"]["shift_count"])
        self.assertEqual(270, dec["summary"]["paid_minutes"])
        self.assertEqual(0, dec["summary"]["estimated_yen"])
        self.assertEqual(1, dec["summary"]["unpriced_shift_count"])
        self.assertEqual(1, dec["summary"]["carry_in_shift_count"])
        self.assertEqual(1, dec["summary"]["event_count"])

    def test_workplace_wage_engine_night_overtime_weekend_transport_cutoff_and_annual_cap(self):
        self.assertEqual(420, count_night_minutes("2026-11-28T22:00", "2026-11-29T05:00"))
        self.assertEqual(120, count_night_minutes("2026-11-28T18:00", "2026-11-29T00:00"))
        self.assertEqual(("2026-10-16", "2026-11-15"), cutoff_period_bounds("2026-11", 15))

        wp = self.store.save_workplace(
            workplace_id="wp-cafe",
            name="駅ナカカフェ",
            hourly_yen=1200,
            night_multiplier=1.25,
            overtime_multiplier=1.25,
            overtime_threshold_minutes=480,
            weekend_bonus_yen=100,
            transport_yen=600,
            default_break_minutes=60,
            cutoff_day=15,
        )
        # Saturday 2026-11-14: 14:00 -> 24:00 (10h total, 60m break -> 9h paid = 540m, 60m overtime, 120m night)
        shift1 = self.store.add(
            "s-sat",
            "shift",
            "土曜通し",
            "2026-11-14T14:00",
            "2026-11-15T00:00",
            break_minutes=60,
            workplace_id=wp["id"],
        )
        # Base: 540m * 1200/60 = 10800
        # Night: 120m * 1200 * 0.25 / 60 = 600
        # Overtime: 60m * 1200 * 0.25 / 60 = 300
        # Weekend: 540m * 100 / 60 = 900
        # Wage only = 12600, Transport = 600, Total = 13200
        self.assertEqual(540, shift1["paid_minutes"])
        self.assertEqual(120, shift1["night_minutes"])
        self.assertEqual(60, shift1["overtime_minutes"])
        self.assertEqual(600, shift1["night_bonus_yen"])
        self.assertEqual(300, shift1["overtime_bonus_yen"])
        self.assertEqual(900, shift1["weekend_bonus_total_yen"])
        self.assertEqual(12600, shift1["wage_only_yen"])
        self.assertEqual(13200, shift1["estimated_yen"])

        # Add an October 20 shift (falls inside November's 15th-cutoff period: 10/16..11/15)
        self.store.add(
            "s-oct20",
            "shift",
            "10月後半シフト",
            "2026-10-20T10:00",
            "2026-10-20T14:00",
            break_minutes=0,
            workplace_id=wp["id"],
        )

        cal_pay = self.store.payroll_payload("2026-11", mode="calendar")
        self.assertEqual(1, cal_pay["month_totals"]["shift_count"])
        self.assertEqual(12600, cal_pay["month_totals"]["wage_yen"])
        self.assertEqual(600, cal_pay["month_totals"]["transport_yen"])
        self.assertEqual(13200, cal_pay["month_totals"]["total_yen"])

        cut_pay = self.store.payroll_payload("2026-11", mode="cutoff")
        self.assertEqual(2, cut_pay["month_totals"]["shift_count"])
        self.assertEqual(12600 + 4800, cut_pay["month_totals"]["wage_yen"])
        self.assertEqual(1200, cut_pay["month_totals"]["transport_yen"])
        self.assertEqual(1030000, cut_pay["annual"]["cap_yen"])
        self.assertEqual(12600 + 4800, cut_pay["annual"]["planned_wage_yen"])
        self.assertEqual(1030000 - (12600 + 4800), cut_pay["annual"]["remaining_planned_yen"])

    def test_old_database_migrates_without_reinterpreting_saved_shift_wages(self):
        self.store.save_workplace("old", "Old", 1100)
        self.store.add("old-shift", "shift", "Old", "2026-04-01T10:00", "2026-04-01T11:00",
                       workplace_id="old", hourly_yen=1100)
        # Recreate the prior schema in this disposable database.
        with closing(sqlite3.connect(self.db_path)) as db, db:
            db.execute("DROP TABLE workplace_wage_rates")
            db.execute("ALTER TABLE workplaces DROP COLUMN break_rules_json")
        upgraded = CalendarStore(self.db_path)
        self.assertEqual([], upgraded.list_workplaces()[0]["break_rules"])
        upgraded.save_workplace("old", "Old", 1100, wage_rates=[dict(effective_from="2026-04", hourly_yen=1400)])
        row = upgraded.get_entry("old-shift")
        self.assertTrue(row["hourly_yen_is_override"])
        self.assertEqual(1100, row["estimated_yen"])

    def test_rate_history_recalculates_only_inherited_shifts_and_annual_pay(self):
        self.store.save_workplace("a", "A", 1100)
        for key, day in (("before", "2026-03-31"), ("first", "2026-04-01"), ("second", "2026-10-12"),
                         ("override", "2026-10-13")):
            self.store.add(key, "shift", key, day + "T10:00", day + "T11:00",
                           workplace_id="a", hourly_yen=1500 if key == "override" else None)
        rates = [dict(effective_from="2026-10-12", hourly_yen=1300, transport_yen=0),
                 dict(effective_from="2026-04", hourly_yen=1250)]
        with mock.patch("calendar_store.current_jst_date", return_value="2026-10-11"):
            wp = self.store.save_workplace("a", "A", 1100, wage_rates=rates, transport_yen=50)
        self.assertEqual(1250, wp["current_hourly_yen"])
        self.assertEqual(1100, wp["hourly_yen"])
        self.assertEqual(["2026-04-01", "2026-10-12"], [r["effective_from"] for r in wp["wage_rates"]])
        self.assertEqual(wp["wage_rates"], self.store.save_workplace("a", "A", 1100, transport_yen=50)["wage_rates"])
        self.assertEqual([1100, 1250, 1300, 1500], [self.store.get_entry(k)["hourly_yen"]
                                                    for k in ("before", "first", "second", "override")])
        self.assertTrue(self.store.get_entry("override")["hourly_yen_is_override"])
        self.assertFalse(self.store.get_entry("second")["hourly_yen_is_override"])
        annual = self.store.payroll_payload("2026-10")["annual"]
        self.assertEqual(5150, annual["planned_wage_yen"])
        self.assertEqual(5250, annual["planned_total_yen"])
        self.store.edit("override", "shift", "edit", "2026-10-13T10:00", "2026-10-13T11:00", workplace_id="a")
        with closing(sqlite3.connect(self.db_path)) as db:
            self.assertEqual([(None,)] * 4, db.execute("SELECT hourly_yen FROM entries").fetchall())
        self.store.save_workplace("a", "A", 1100, wage_rates=[])
        self.assertEqual(4400, self.store.payroll_payload("2026-10")["annual"]["planned_wage_yen"])

    def test_jp_holidays_and_payday_adjustments(self):
        from datetime import date

        self.assertTrue(is_jp_holiday(date(2026, 1, 1)))    # 元日
        self.assertTrue(is_jp_holiday(date(2026, 1, 12)))   # 成人の日 (2nd Mon)
        self.assertTrue(is_jp_holiday(date(2026, 3, 20)))   # 春分の日 2026
        self.assertTrue(is_jp_holiday(date(2026, 5, 6)))    # 振替休日 (May 3 Sun -> May 4,5 base -> May 6 Wed)
        self.assertTrue(is_jp_holiday(date(2026, 9, 22)))   # 国民の休日 (Sep 21 敬老の日, Sep 23 秋分の日)
        self.assertFalse(is_jp_holiday(date(2026, 11, 24)))

        # 2026-11: next month Dec 25 (Fri -> unchanged)
        self.assertEqual("2026-12-25", compute_payday_date("2026-11", 1, 25, "none"))
        # 2026-12 last day is Thu 2026-12-31
        self.assertEqual("2026-12-31", compute_payday_date("2026-12", 0, 0, "before"))
        # 2026-10-31 is Saturday -> before=2026-10-30, after=2026-11-02
        self.assertEqual("2026-10-30", compute_payday_date("2026-10", 0, 0, "before"))
        self.assertEqual("2026-11-02", compute_payday_date("2026-10", 0, 0, "after"))
        # 2026-11-23 is Mon (勤労感謝の日), before -> Fri 2026-11-20, after -> Tue 2026-11-24
        self.assertEqual("2026-11-20", compute_payday_date("2026-10", 1, 23, "before"))
        self.assertEqual("2026-11-24", compute_payday_date("2026-10", 1, 23, "after"))

    def test_daily_pay_monthly_transport_and_cap_and_holiday_night(self):
        # 1. Daily pay workplace suppresses hourly overtime/night allowances
        daily_wp = self.store.save_workplace(
            workplace_id="wp-daily",
            name="イベント設営",
            hourly_yen=0,
            pay_type="daily",
            daily_yen=12000,
            transport_mode="monthly",
            transport_yen=4000,
            payday_month_offset=1,
            payday_day=15,
            payday_holiday_shift="before",
        )
        d_shift1 = self.store.add(
            "d1", "shift", "イベント1", "2026-11-14T14:00", "2026-11-15T01:00",
            break_minutes=60, workplace_id=daily_wp["id"],
        )
        self.assertEqual("daily", d_shift1["pay_type"])
        self.assertFalse(d_shift1["daily_yen_is_override"])
        self.assertEqual(12000, d_shift1["wage_only_yen"])
        self.assertEqual(0, d_shift1.get("overtime_minutes", 0))
        self.assertEqual(0, d_shift1.get("effective_transport_yen", 0))

        overridden_daily = self.store.edit(
            "d1", "shift", "イベント1", "2026-11-14T14:00", "2026-11-15T01:00",
            break_minutes=60, workplace_id=daily_wp["id"], daily_yen=13500,
        )
        self.assertTrue(overridden_daily["daily_yen_is_override"])
        self.assertEqual(13500, overridden_daily["wage_only_yen"])
        restored_daily = self.store.edit(
            "d1", "shift", "イベント1", "2026-11-14T14:00", "2026-11-15T01:00",
            break_minutes=60, workplace_id=daily_wp["id"],
        )
        self.assertFalse(restored_daily["daily_yen_is_override"])
        self.assertEqual(12000, restored_daily["wage_only_yen"])

        self.store.add(
            "d2", "shift", "イベント2", "2026-11-21T09:00", "2026-11-21T18:00",
            break_minutes=60, workplace_id=daily_wp["id"],
        )

        # 2. Hourly workplace with daily transport monthly cap + Wed/JP holidays + yen night + holiday night
        cap_wp = self.store.save_workplace(
            workplace_id="wp-cap",
            name="塾チューター",
            hourly_yen=1500,
            transport_mode="daily",
            transport_yen=800,
            transport_monthly_cap_yen=1000,
            holiday_days=[2],  # Wednesday
            holiday_include_jp_holidays=True,
            weekend_bonus_yen=200,
            night_start_minute=23 * 60,  # 23:00
            night_end_minute=6 * 60,     # 06:00
            night_bonus_mode="yen",
            night_bonus_yen=400,
            holiday_night_enabled=True,
            holiday_night_bonus_mode="yen",
            holiday_night_bonus_yen=600,
            overtime_threshold_minutes=360,
            overtime_bonus_mode="yen",
            overtime_bonus_yen=300,
        )
        # Mon 2026-11-23 is 勤労感謝の日 (JP holiday): 18:00 -> 24:00 (6h paid=360m, no overtime)
        # Night (23:00-24:00) = 60m using holiday-night yen rate 600 -> +600
        # Holiday base bonus = 360m * 200/60 = 1200
        # Base = 360m * 1500/60 = 9000 -> wage = 10800, trans = 800
        s_hol = self.store.add(
            "h1", "shift", "祝日シフト", "2026-11-23T18:00", "2026-11-24T00:00",
            workplace_id=cap_wp["id"],
        )
        self.assertEqual(60, s_hol["night_minutes"])
        self.assertEqual(600, s_hol["night_bonus_yen"])
        self.assertEqual(1200, s_hol["weekend_bonus_total_yen"])
        self.assertEqual(10800, s_hol["wage_only_yen"])

        # Tue 2026-11-24 (weekday, not holiday): 15:00 -> 24:00 (9h=540m, OT=180m*300/60=900, night=60m*400/60=400)
        # Base = 540 * 1500/60 = 13500 -> wage = 14800, trans = 800 (total wp trans = 1600 -> capped at 1000!)
        s_wk = self.store.add(
            "h2", "shift", "平日延長", "2026-11-24T15:00", "2026-11-25T00:00",
            workplace_id=cap_wp["id"],
        )
        self.assertEqual(180, s_wk["overtime_minutes"])
        self.assertEqual(900, s_wk["overtime_bonus_yen"])
        self.assertEqual(400, s_wk["night_bonus_yen"])
        self.assertEqual(14800, s_wk["wage_only_yen"])

        pay = self.store.payroll_payload("2026-11")
        # Monthly breakdown: wp-daily gets 2*12000 + 4000 (once!), wp-cap gets 25600 + 1000 (capped from 1600)
        by_id = {b["workplace_id"]: b for b in pay["workplace_breakdown"]}
        self.assertEqual(24000, by_id["wp-daily"]["wage_yen"])
        self.assertEqual(4000, by_id["wp-daily"]["transport_yen"])
        self.assertEqual(28000, by_id["wp-daily"]["total_yen"])
        self.assertEqual("2026-12-15", by_id["wp-daily"]["payday_date"])
        self.assertTrue(by_id["wp-cap"]["transport_capped"])
        self.assertEqual(1000, by_id["wp-cap"]["transport_yen"])
        self.assertEqual(5000, pay["month_totals"]["transport_yen"])
        self.assertEqual(49600, pay["month_totals"]["wage_yen"])
        self.assertEqual(54600, pay["month_totals"]["total_yen"])
        self.assertEqual(4, len(pay["calendar_shifts"]))

    def test_one_off_shifts_and_adjustments_and_full_rate_revisions(self):
        # One-off daily shift with blank title defaults to 単発バイト and sets adjustments
        oo_daily = self.store.add(
            "oo-1", "shift", "", "2026-11-10T09:00", "2026-11-10T17:00",
            break_minutes=60,
            is_one_off=True,
            pay_type="daily",
            daily_yen=9500,
            payday_date="2026-11-15",
            transport_yen=500,
            color_key="warning",
            adjustments=[{"label": "昼食補助", "amount_yen": 1000}, {"label": "源泉徴収", "amount_yen": -300}],
        )
        self.assertEqual("単発バイト", oo_daily["title"])
        self.assertTrue(oo_daily["is_one_off"])
        self.assertEqual(700, oo_daily["adjustments_yen"])
        self.assertEqual(10200, oo_daily["wage_only_yen"])
        self.assertEqual(10700, oo_daily["estimated_yen"])

        # One-off hourly shift with night + overtime
        oo_hr = self.store.add(
            "oo-2", "shift", "倉庫夜勤単発", "2026-11-12T20:00", "2026-11-13T05:00",
            break_minutes=0,
            is_one_off=True,
            pay_type="hourly",
            hourly_yen=1400,
            night_multiplier=1.25,
            overtime_multiplier=1.25,
            overtime_threshold_minutes=480,
            payday_date="2026-11-20",
        )
        # 540m paid: base=12600, night=420m*1400*0.25/60=2450, ot=60m*1400*0.25/60=350 -> 15400
        self.assertEqual(15400, oo_hr["estimated_yen"])

        # Cannot combine is_one_off=True with workplace_id
        self.store.save_workplace("wp1", "Regular", 1200)
        with self.assertRaises(CalendarError) as err:
            self.store.add(
                "oo-bad", "shift", "Bad", "2026-11-11T10:00", "2026-11-11T12:00",
                workplace_id="wp1", is_one_off=True,
            )
        self.assertEqual("invalid_one_off", err.exception.code)

        # Full-field wage rate revision overriding overtime threshold + daily switch
        self.store.save_workplace(
            "wp1", "Regular", 1200,
            wage_rates=[
                {"effective_from": "2026-11-15", "hourly_yen": 1400, "overtime_threshold_minutes": 360, "transport_yen": 700}
            ],
        )
        s_rev = self.store.add(
            "s-rev", "shift", "Regular", "2026-11-16T09:00", "2026-11-16T16:00",
            workplace_id="wp1",
        )
        # 420m paid, new OT threshold 360 -> 60m OT * 1400 * 0.25 / 60 = 350; base = 9800; trans = 700 -> 10850
        self.assertEqual(60, s_rev["overtime_minutes"])
        self.assertEqual(10850, s_rev["estimated_yen"])

        pay = self.store.payroll_payload("2026-11")
        names = [b["workplace_name"] for b in pay["workplace_breakdown"]]
        self.assertIn("単発バイト", names)
        self.assertEqual(700, pay["month_totals"]["adjustments_yen"])

    def test_tiered_breaks_and_minute_precision_overtime(self):
        rules = [dict(min_shift_minutes=480, break_minutes=60), dict(min_shift_minutes=360, break_minutes=45)]
        wp = self.store.save_workplace("a", "A", 1200, overtime_threshold_minutes=450, break_rules=rules)
        self.assertEqual([0, 45, 60], [resolve_default_break_minutes(wp, minutes) for minutes in (240, 390, 540)])
        self.assertEqual(45, resolve_default_break_minutes(wp, 360))
        self.assertEqual(60, resolve_default_break_minutes(wp, 480))
        self.assertEqual(sorted(rules, key=lambda r: r["min_shift_minutes"]), wp["break_rules"])
        shift = self.store.add(None, "shift", "A", "2026-04-01T09:00", "2026-04-01T17:00", workplace_id="a")
        self.assertEqual(30, shift["overtime_minutes"])
        self.assertEqual(150, shift["overtime_bonus_yen"])
        self.assertEqual(wp["break_rules"], self.store.save_workplace("a", "A", 1200)["break_rules"])
        wp = self.store.save_workplace("a", "A", 1200, break_rules=[], default_break_minutes=10)
        self.assertEqual(10, resolve_default_break_minutes(wp, 240))

    def test_invalid_rates_and_breaks_leave_saved_history_intact(self):
        rate = dict(effective_from="2026-04", hourly_yen=1250)
        rule = dict(min_shift_minutes=360, break_minutes=45)
        wp = self.store.save_workplace("a", "A", 1100, wage_rates=[rate], break_rules=[rule])
        bad_rates = [[rate, dict(rate, effective_from="2026-04-01")], [dict(rate, effective_from="2026-02-30")],
                     [dict(rate, hourly_yen=True)], [dict(rate, night_multiplier=0.9)], [dict(rate, transport_yen=-1)]]
        patches = ([dict(wage_rates=value) for value in bad_rates] +
                   [dict(break_rules=[rule, rule]), dict(break_rules=[dict(rule, break_minutes=360)]),
                    dict(overtime_threshold_minutes=0), dict(overtime_threshold_minutes=1441)])
        for patch in patches:
            with self.subTest(patch=patch), self.assertRaises(CalendarError) as error:
                self.store.save_workplace("a", "A", 2000, **patch)
            self.assertEqual(422, error.exception.status)
        self.assertEqual(wp, self.store.list_workplaces()[0])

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


class DeadlineSyncAndTodayHubTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name)
        self.home = self.root / "hermes_home"
        self.home.mkdir(parents=True)
        self.career_dir = self.root / "career"
        self.career_dir.mkdir(parents=True)
        self.env_patch = mock.patch.dict(os.environ, {"CAREER_DATA_DIR": str(self.career_dir)}, clear=False)
        self.env_patch.start()
        os.environ.pop("HERMES_CALENDAR_DB", None)
        self.store = CalendarStore(home=self.home)
        self._seed_career_db()
        self._seed_today_db()

    def tearDown(self):
        self.env_patch.stop()
        invalidate_google_cache()
        self.tmp.cleanup()

    def _seed_career_db(self):
        db = sqlite3.connect(self.career_dir / "career.sqlite3")
        with db:
            db.execute("CREATE TABLE entities (kind TEXT, id TEXT, data TEXT)")
            rows = [
                ("companies", "comp-1", {"name": "株式会社サンプル"}),
                ("tasks", "t-es", {"company_id": "comp-1", "title": "ES提出", "deadline": "2026-11-28T23:59", "status": "todo"}),
                ("deadlines", "d-overdue", {"company_id": "comp-1", "title": "適性検査", "deadline": "2026-11-26", "status": "todo"}),
                ("events", "ev-int", {"company_id": "comp-1", "title": "一次面接", "scheduledAt": "2026-11-28T14:00", "endAt": "2026-11-28T15:00"}),
                ("tasks", "t-done", {"company_id": "comp-1", "title": "完了済タスク", "deadline": "2026-11-28", "status": "done"}),
            ]
            for k, i, d in rows:
                db.execute("INSERT INTO entities VALUES (?, ?, ?)", (k, i, json.dumps(d, ensure_ascii=False)))
        db.close()

    def _seed_today_db(self):
        today_dir = self.home / "today_home"
        today_dir.mkdir(parents=True)
        db = sqlite3.connect(today_dir / "plan.sqlite3")
        with db:
            db.execute("CREATE TABLE state (key TEXT PRIMARY KEY, value TEXT)")
            db.execute("CREATE TABLE tasks (id TEXT PRIMARY KEY, payload TEXT, done INTEGER)")
            db.execute("CREATE TABLE task_preferences (task_id TEXT PRIMARY KEY, interested INTEGER)")
            db.execute("CREATE TABLE requests (id TEXT PRIMARY KEY, day TEXT, state TEXT, started TEXT)")
            db.execute("INSERT INTO state VALUES ('settings', ?)", (json.dumps({"enabled": True}),))
            db.execute("INSERT INTO state VALUES ('day', '2026-11-28')")
            db.execute("INSERT INTO state VALUES ('checked_at', '2026-11-28T09:00:00+09:00')")
            # Duplicate of Career ES deadline (should dedupe in Today Hub!)
            db.execute(
                "INSERT INTO tasks VALUES (?, ?, 0)",
                (
                    "dup-es",
                    json.dumps(
                        {
                            "title": "株式会社サンプル ES提出",
                            "reason": "メール案内",
                            "source": "gmail",
                            "priority": 1,
                            "deadline": "2026-11-28T23:59",
                            "actionability": "actionable",
                        },
                        ensure_ascii=False,
                    ),
                ),
            )
            # Distinct manaba assignment
            db.execute(
                "INSERT INTO tasks VALUES (?, ?, 0)",
                (
                    "manaba-1",
                    json.dumps(
                        {
                            "title": "経済学レポート提出",
                            "reason": "manaba課題",
                            "source": "manaba",
                            "priority": 1,
                            "deadline": "2026-11-29T17:00",
                            "actionability": "actionable",
                            "url": "https://manaba.hit-u.ac.jp/ct/report_1",
                        },
                        ensure_ascii=False,
                    ),
                ),
            )
        db.close()

    def test_deadlines_and_interviews_sync_to_calendar_and_dedupe_in_today_hub(self):
        res = sync_deadlines_to_store(self.store, self.home)
        self.assertEqual(3, res["career"]["upserted"])  # ES deadline, overdue deadline, interview event
        self.assertEqual(2, res["today_home"]["upserted"])

        nov = self.store.list_month("2026-11")
        ids = {e["id"] for e in nov}
        self.assertIn("deadline:career:tasks:t-es", ids)
        self.assertIn("deadline:career:deadlines:d-overdue", ids)
        self.assertIn("event:career:ev-int", ids)
        self.assertIn("deadline:today:manaba-1", ids)
        self.assertNotIn("deadline:career:tasks:t-done", ids)

        # Manual todo with add_to_calendar=True creates calendar deadline too
        todo = self.store.add_todo("ゼミ資料印刷", due_date="2026-11-28T13:00", priority=1, add_to_calendar=True)
        self.assertIsNotNone(self.store.get_entry(f"deadline:todo:{todo['id']}"))

        fake_gcal = lambda *args, **kwargs: (
            [
                {
                    "id": "gcal:primary:g1",
                    "kind": "event",
                    "title": "Google打ち合わせ",
                    "start": "2026-11-28T11:00",
                    "end": "2026-11-28T12:00",
                    "break_minutes": 0,
                    "hourly_yen": None,
                    "source": "google",
                    "readonly": True,
                }
            ],
            {"connected": True, "error": None, "calendars_count": 1},
        )
        hub = build_today_hub(
            self.store,
            self.home,
            include_google=True,
            now_jst=datetime(2026, 11, 28, 10, 0, tzinfo=JST),
            google_fetcher=fake_gcal,
        )
        # Schedule includes Google event + Career interview + today's deadlines
        sched_titles = [s["title"] for s in hub["schedule"]]
        self.assertIn("Google打ち合わせ", sched_titles)
        self.assertIn("株式会社サンプル 一次面接", sched_titles)

        # Deduplication: "株式会社サンプル ES提出" appears only ONCE in active tasks
        es_matches = [t for t in hub["tasks"] if "ES提出" in t["title"]]
        self.assertEqual(1, len(es_matches))
        self.assertTrue(es_matches[0]["in_calendar"])

        # Overdue career deadline is NOT silently dropped!
        overdue_titles = [t["title"] for t in hub["overdue"]]
        self.assertIn("株式会社サンプル 適性検査", overdue_titles)

        # Deleting manual todo removes its calendar entry too
        self.store.delete_todo(todo["id"])
        self.assertIsNone(self.store.get_entry(f"deadline:todo:{todo['id']}"))

    def test_today_home_json_state_and_eligibility_projection(self):
        # Write real today_home JSON-encoded state values and eligibility payloads
        db = sqlite3.connect(self.home / "today_home" / "plan.sqlite3")
        with db:
            db.execute("INSERT OR REPLACE INTO state VALUES ('day', ?)", (json.dumps("2026-11-28"),))
            db.execute(
                "INSERT OR REPLACE INTO state VALUES ('checked_at', ?)",
                (json.dumps("2026-11-28T08:30:00+09:00"),),
            )
            # Confirmed coursework (no actionability field stored in DB, only eligibility!)
            db.execute(
                "INSERT INTO tasks VALUES (?, ?, 0)",
                (
                    "manaba-elig",
                    json.dumps(
                        {
                            "title": "統計学課題3",
                            "reason": "manaba未提出",
                            "source": "manaba",
                            "priority": 1,
                            "deadline": "2026-11-28T18:00",
                            "eligibility": {
                                "kind": "coursework",
                                "user_intent": "confirmed",
                                "action_status": "pending",
                                "deadline_policy": "closes",
                            },
                        },
                        ensure_ascii=False,
                    ),
                ),
            )
            # Optional mail promoted by user (interested = 1) with status_unknown
            db.execute(
                "INSERT INTO tasks VALUES (?, ?, 0)",
                (
                    "mail-promoted",
                    json.dumps(
                        {
                            "title": "インターン説明会申込",
                            "reason": "案内メール",
                            "source": "gmail",
                            "priority": 2,
                            "deadline": "2026-11-29T12:00",
                            "eligibility": {
                                "kind": "optional",
                                "user_intent": "inferred",
                                "action_status": "unknown",
                                "deadline_policy": "closes",
                            },
                        },
                        ensure_ascii=False,
                    ),
                ),
            )
            db.execute("INSERT INTO task_preferences VALUES ('mail-promoted', 1)")
            # Optional mail NOT promoted (stays in review_count)
            db.execute(
                "INSERT INTO tasks VALUES (?, ?, 0)",
                (
                    "mail-review",
                    json.dumps(
                        {
                            "title": "任意のセミナー案内",
                            "reason": "案内メール",
                            "source": "gmail",
                            "priority": 3,
                            "deadline": "2026-11-30T12:00",
                            "eligibility": {
                                "kind": "optional",
                                "user_intent": "unknown",
                                "action_status": "pending",
                                "deadline_policy": "closes",
                            },
                        },
                        ensure_ascii=False,
                    ),
                ),
            )
        db.close()

        hub = build_today_hub(
            self.store,
            self.home,
            include_google=False,
            now_jst=datetime(2026, 11, 28, 10, 0, tzinfo=JST),
        )
        self.assertEqual("2026-11-28", hub["today_plan_meta"]["plan_day"])
        self.assertEqual("2026-11-28T08:30:00+09:00", hub["today_plan_meta"]["checked_at"])
        self.assertTrue(hub["today_plan_meta"]["fresh"])

        task_titles = [t["title"] for t in hub["tasks"]]
        self.assertIn("統計学課題3", task_titles)
        self.assertIn("インターン説明会申込", task_titles)
        self.assertNotIn("任意のセミナー案内", task_titles)
        self.assertEqual(1, hub["review_count"])
        self.assertIsNotNone(self.store.get_entry("deadline:today:manaba-elig"))
        self.assertIsNotNone(self.store.get_entry("deadline:today:mail-promoted"))
        self.assertIsNone(self.store.get_entry("deadline:today:mail-review"))


class GoogleCalendarSyncTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.home = Path(self.tmp.name)
        mcp_dir = self.home / "mcp-tokens"
        mcp_dir.mkdir(parents=True)
        (mcp_dir / "google-calendar.json").write_text(
            json.dumps({"access_token": "tok-1", "expires_at": 9999999999}), encoding="utf-8"
        )
        invalidate_google_cache()

    def tearDown(self):
        invalidate_google_cache()
        self.tmp.cleanup()

    def test_fetch_deduplicates_hermes_pushed_events_and_push_sets_extended_property(self):
        def fake_http(url, method="GET", headers=None, payload=None, form_data=None):
            if method == "GET" and "/events?" in url:
                return 200, {
                    "items": [
                        {
                            "id": "ev-external",
                            "summary": "大学講義",
                            "start": {"dateTime": "2026-11-28T09:00:00+09:00"},
                            "end": {"dateTime": "2026-11-28T10:30:00+09:00"},
                        },
                        {
                            "id": "ev-pushed",
                            "summary": "[シフト] カフェ",
                            "start": {"dateTime": "2026-11-28T18:00:00+09:00"},
                            "end": {"dateTime": "2026-11-28T22:00:00+09:00"},
                            "extendedProperties": {"private": {"hermesEntryId": "shift-1"}},
                        },
                    ]
                }
            if method == "POST" and "/events" in url:
                self.assertEqual("shift-1", payload["extendedProperties"]["private"]["hermesEntryId"])
                return 200, {"id": "ev-pushed", "htmlLink": "https://calendar.google.com/event?eid=1"}
            return 404, {}

        pushed = push_google_entry(
            self.home,
            {"id": "shift-1", "kind": "shift", "title": "カフェ", "start": "2026-11-28T18:00", "end": "2026-11-28T22:00"},
            http_fn=fake_http,
        )
        self.assertEqual("ev-pushed", pushed["google_event_id"])

        events, status = fetch_google_events(
            self.home,
            "2026-11-01T00:00",
            "2026-11-30T23:59",
            known_hermes_google_ids={"ev-pushed"},
            known_hermes_entry_ids={"shift-1"},
            http_fn=fake_http,
        )
        self.assertTrue(status["connected"])
        self.assertEqual(["gcal:primary:ev-external"], [e["id"] for e in events])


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
        self.env_patch = mock.patch.dict(os.environ, {"CAREER_DATA_DIR": str(Path(self.tmp.name) / "no-career")}, clear=False)
        self.env_patch.start()
        os.environ.pop("HERMES_CALENDAR_DB", None)

        def resolver(profile):
            target = profile or "default"
            if target not in self.homes:
                raise CalendarError("profile_missing", "missing", 404)
            return self.homes[target], target

        self.app = FastAPI()
        self.app.include_router(
            calendar_api.create_router(
                resolver=resolver,
                google_events_fn=lambda *a, **kw: ([], {"connected": False, "error": None, "calendars_count": 0}),
            ),
            prefix="/api/plugins/hermes_calendar",
        )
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

            # Workplaces + payroll API round-trip
            wp_res = self.client.post(
                "/api/plugins/hermes_calendar/workplaces?profile=default",
                json={"name": "塾講師", "hourly_yen": 1800, "transport_yen": 500},
            )
            self.assertEqual(200, wp_res.status_code)
            wp_id = wp_res.json()["workplace"]["id"]

            # Mobile edits end time, break minutes, and links workplace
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

            payroll_res = self.client.get("/api/plugins/hermes_calendar/payroll?month=2026-11&profile=default")
            self.assertEqual(200, payroll_res.status_code)
            self.assertEqual(8700, payroll_res.json()["month_totals"]["total_yen"])
            self.assertEqual(wp_id, payroll_res.json()["workplaces"][0]["id"])
            self.assertEqual(["night-1"], [s["id"] for s in payroll_res.json()["calendar_shifts"]])

            # API round-trip for one-off shift with adjustments
            oo_res = self.client.post(
                "/api/plugins/hermes_calendar/entries?profile=default",
                json={
                    "kind": "shift",
                    "title": "",
                    "start": "2026-11-22T10:00",
                    "end": "2026-11-22T18:00",
                    "break_minutes": 60,
                    "is_one_off": True,
                    "pay_type": "daily",
                    "daily_yen": 11000,
                    "payday_date": "2026-11-25",
                    "transport_yen": 600,
                    "color_key": "success",
                    "adjustments": [{"label": "手当", "amount_yen": 500}],
                },
            )
            self.assertEqual(200, oo_res.status_code)
            self.assertEqual("単発バイト", oo_res.json()["entry"]["title"])
            self.assertEqual(12100, oo_res.json()["entry"]["estimated_yen"])
            self.assertEqual(200, self.client.delete(f"/api/plugins/hermes_calendar/entries/{oo_res.json()['entry']['id']}?profile=default").status_code)

            # Manual todo API + Today Hub round-trip
            todo_res = self.client.post(
                "/api/plugins/hermes_calendar/todos?profile=default",
                json={"title": "書類提出", "due_date": "2026-11-28", "priority": 1, "add_to_calendar": True},
            )
            self.assertEqual(200, todo_res.status_code)
            todo_id = todo_res.json()["todo"]["id"]

            hub_res = self.client.get("/api/plugins/hermes_calendar/today-hub?profile=default")
            self.assertEqual(200, hub_res.status_code)
            all_hub = hub_res.json()["tasks"] + hub_res.json()["overdue"]
            self.assertTrue(any(t["raw_id"] == todo_id for t in all_hub))

            patch_res = self.client.patch(
                f"/api/plugins/hermes_calendar/todos/{todo_id}?profile=default",
                json={"done": True},
            )
            self.assertEqual(200, patch_res.status_code)
            self.assertTrue(patch_res.json()["todo"]["done"])

            # Delete shift
            deleted = self.client.delete("/api/plugins/hermes_calendar/entries/night-1?profile=default")
            self.assertEqual(200, deleted.status_code)
            self.assertEqual({"id": "night-1", "deleted": True}, deleted.json())
            self.assertEqual([], agent.call("calendar_month", {"month": "2026-12"})["entries"])


if __name__ == "__main__":
    unittest.main()
