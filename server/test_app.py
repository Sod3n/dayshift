#!/usr/bin/env python3
"""Unit & HTTP integration tests for DayShift backend."""

from __future__ import annotations

import json
import os
import tempfile
import threading
import unittest
from datetime import datetime, timezone
from http.server import ThreadingHTTPServer
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from app import DayShiftStore, compute_logical_day, make_handler


class LogicalDayTests(unittest.TestCase):
    def test_before_and_after_6am_rollover(self) -> None:
        # Europe/Riga is UTC+2 in December (2026-12-16)
        # 2026-12-16 23:30 local = 21:30Z -> logical 2026-12-16, not late night
        d1 = compute_logical_day(datetime(2026, 12, 16, 21, 30, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d1.logical_date_str, "2026-12-16")
        self.assertFalse(d1.is_late_night)
        self.assertEqual(d1.next_reset_at.strftime("%Y-%m-%d %H:%M"), "2026-12-17 06:00")

        # 2026-12-17 02:45 local = 00:45Z -> STILL logical 2026-12-16, late night = True!
        d2 = compute_logical_day(datetime(2026, 12, 17, 0, 45, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d2.logical_date_str, "2026-12-16")
        self.assertTrue(d2.is_late_night)
        self.assertEqual(d2.next_reset_at.strftime("%Y-%m-%d %H:%M"), "2026-12-17 06:00")

        # 2026-12-17 05:59 local = 03:59Z -> STILL logical 2026-12-16
        d3 = compute_logical_day(datetime(2026, 12, 17, 3, 59, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d3.logical_date_str, "2026-12-16")
        self.assertTrue(d3.is_late_night)

        # 2026-12-17 06:00 local = 04:00Z -> rolls over to 2026-12-17!
        d4 = compute_logical_day(datetime(2026, 12, 17, 4, 0, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d4.logical_date_str, "2026-12-17")
        self.assertFalse(d4.is_late_night)
        self.assertEqual(d4.next_reset_at.strftime("%Y-%m-%d %H:%M"), "2026-12-18 06:00")


class DayShiftApiTests(unittest.TestCase):
    def setUp(self) -> None:
        os.environ["DAYSHIFT_QUIET"] = "1"
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmp.name, "test.db")
        # Start at 2026-12-17 02:30 Europe/Riga (00:30Z) -> logical day 2026-12-16
        self.current_utc = datetime(2026, 12, 17, 0, 30, tzinfo=timezone.utc)
        self.store = DayShiftStore(
            self.db_path,
            default_tz="Europe/Riga",
            default_day_start=6,
            clock=lambda: self.current_utc,
        )
        self.token = "test-secret-token"
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), make_handler(self.store, self.token))
        self.port = self.server.server_address[1]
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.server.shutdown()
        self.server.server_close()
        self.store.close()
        self.tmp.cleanup()

    def _req(self, method: str, path: str, body: dict | None = None, auth: bool = True) -> tuple[int, dict]:
        headers = {"Content-Type": "application/json"}
        if auth:
            headers["Authorization"] = f"Bearer {self.token}"
        data = json.dumps(body).encode("utf-8") if body is not None else None
        req = Request(f"http://127.0.0.1:{self.port}{path}", data=data, headers=headers, method=method)
        try:
            with urlopen(req) as resp:
                return resp.status, json.loads(resp.read().decode("utf-8"))
        except HTTPError as err:
            return err.code, json.loads(err.read().decode("utf-8"))

    def test_auth_and_health(self) -> None:
        status, body = self._req("GET", "/health", auth=False)
        self.assertEqual(status, 200)
        self.assertTrue(body["ok"])

        status, _ = self._req("GET", "/api/today", auth=False)
        self.assertEqual(status, 401)

    def test_late_night_tasks_and_calories_rollover_at_6am(self) -> None:
        # At 02:30 local (still 2026-12-16): create before-sleep recurring task + one-off task
        s1, sleep_task = self._req(
            "POST",
            "/api/tasks",
            {"title": "Brush teeth", "section": "before_sleep", "is_recurring": True},
        )
        self.assertEqual(s1, 201)

        s2, oneoff = self._req(
            "POST",
            "/api/tasks",
            {"title": "Pack charger", "section": "before_sleep", "is_recurring": False},
        )
        self.assertEqual(s2, 201)

        # Complete both at 02:30 local (logged under 2026-12-16)
        self._req("POST", f"/api/tasks/{sleep_task['id']}/toggle")
        self._req("POST", f"/api/tasks/{oneoff['id']}/toggle")

        # Log a late-night snack at 02:30 local -> lands on 2026-12-16!
        s3, cal_res = self._req("POST", "/api/calories", {"kcal": 320, "label": "Late yogurt"})
        self.assertEqual(s3, 201)
        self.assertEqual(cal_res["entry"]["logical_date"], "2026-12-16")
        self.assertEqual(cal_res["calories"]["total_kcal"], 320)

        # Check /api/today at 05:55 local (still 2026-12-16)
        self.current_utc = datetime(2026, 12, 17, 3, 55, tzinfo=timezone.utc)
        _, today_before = self._req("GET", "/api/today")
        self.assertEqual(today_before["logical_date"], "2026-12-16")
        self.assertTrue(today_before["is_late_night"])
        self.assertEqual(today_before["calories"]["total_kcal"], 320)
        self.assertEqual(len(today_before["tasks"]), 2)
        self.assertTrue(all(t["completed"] for t in today_before["tasks"]))

        # Cross 06:00 local -> 2026-12-17!
        self.current_utc = datetime(2026, 12, 17, 4, 1, tzinfo=timezone.utc)
        _, today_after = self._req("GET", "/api/today")
        self.assertEqual(today_after["logical_date"], "2026-12-17")
        self.assertFalse(today_after["is_late_night"])
        self.assertEqual(today_after["calories"]["total_kcal"], 0)
        # Recurring before-sleep task resets to unchecked; completed one-off task drops off!
        self.assertEqual(len(today_after["tasks"]), 1)
        self.assertEqual(today_after["tasks"][0]["id"], sleep_task["id"])
        self.assertFalse(today_after["tasks"][0]["completed"])
        self.assertEqual(today_after["tasks"][0]["streak"], 1)

        # Past day history still intact
        _, yesterday = self._req("GET", "/api/today?date=2026-12-16")
        self.assertEqual(yesterday["calories"]["total_kcal"], 320)
        self.assertEqual(len(yesterday["tasks"]), 2)

    def test_settings_update_and_summary(self) -> None:
        status, updated = self._req(
            "PATCH",
            "/api/settings",
            {"day_start_hour": 5, "calorie_target": 2300, "quick_calories": [150, 300, 500]},
        )
        self.assertEqual(status, 200)
        self.assertEqual(updated["day_start_hour"], 5)
        self.assertEqual(updated["calorie_target"], 2300)
        self.assertEqual(updated["quick_calories"], [150, 300, 500])

        status, summary = self._req("GET", "/api/summary?days=3")
        self.assertEqual(status, 200)
        self.assertEqual(len(summary["days"]), 3)


if __name__ == "__main__":
    unittest.main()
