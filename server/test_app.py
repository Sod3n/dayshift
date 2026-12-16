#!/usr/bin/env python3
"""Unit & HTTP integration tests for DayShift backend."""

from __future__ import annotations

import json
import os
import sqlite3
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
        d1 = compute_logical_day(datetime(2026, 12, 16, 21, 30, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d1.logical_date_str, "2026-12-16")
        self.assertFalse(d1.is_late_night)
        self.assertEqual(d1.next_reset_at.strftime("%Y-%m-%d %H:%M"), "2026-12-17 06:00")

        d2 = compute_logical_day(datetime(2026, 12, 17, 0, 45, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d2.logical_date_str, "2026-12-16")
        self.assertTrue(d2.is_late_night)

        d3 = compute_logical_day(datetime(2026, 12, 17, 3, 59, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d3.logical_date_str, "2026-12-16")
        self.assertTrue(d3.is_late_night)

        d4 = compute_logical_day(datetime(2026, 12, 17, 4, 0, tzinfo=timezone.utc), "Europe/Riga", 6)
        self.assertEqual(d4.logical_date_str, "2026-12-17")
        self.assertFalse(d4.is_late_night)


class DayShiftApiTests(unittest.TestCase):
    def setUp(self) -> None:
        os.environ["DAYSHIFT_QUIET"] = "1"
        self.tmp = tempfile.TemporaryDirectory()
        self.db_path = os.path.join(self.tmp.name, "test.db")
        # 2026-12-17 02:30 Europe/Riga (00:30Z) -> logical day 2026-12-16 (Wednesday, isoweekday=3)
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
        self.assertEqual(body["api_version"], 3)

        status, _ = self._req("GET", "/api/today", auth=False)
        self.assertEqual(status, 401)

    def test_general_counters_and_6am_rollover(self) -> None:
        # Default Calories counter is seeded automatically
        _, today = self._req("GET", "/api/today")
        self.assertEqual(len(today["counters"]), 1)
        self.assertEqual(today["counters"][0]["id"], "calories")
        self.assertEqual(today["counters"][0]["direction"], "max")

        # Create a second counter: Water (min goal, ml)
        s_create, water = self._req(
            "POST",
            "/api/counters",
            {"name": "Water", "unit": "ml", "target": 2500, "direction": "min", "quick_adds": [250, 500]},
        )
        self.assertEqual(s_create, 201)
        self.assertEqual(water["name"], "Water")
        self.assertEqual(water["remaining"], 2500)

        # Log late-night snack at 02:30 local -> 2026-12-16
        s_log, cal_res = self._req(
            "POST",
            "/api/counters/calories/entries",
            {"amount": 320, "label": "Late yogurt"},
        )
        self.assertEqual(s_log, 201)
        self.assertEqual(cal_res["entry"]["logical_date"], "2026-12-16")
        self.assertEqual(cal_res["counter"]["total"], 320)
        self.assertEqual(cal_res["counter"]["remaining"], 1680)

        # Log water
        s_w, w_res = self._req("POST", f"/api/counters/{water['id']}/entries", {"amount": 500})
        self.assertEqual(s_w, 201)
        self.assertEqual(w_res["counter"]["total"], 500)

        # Edit water target
        s_upd, w_upd = self._req("PATCH", f"/api/counters/{water['id']}", {"target": 2000})
        self.assertEqual(s_upd, 200)
        self.assertEqual(w_upd["remaining"], 1500)

        # Cross 06:00 local -> 2026-12-17: both counters reset to 0!
        self.current_utc = datetime(2026, 12, 17, 4, 1, tzinfo=timezone.utc)
        _, next_day = self._req("GET", "/api/today")
        self.assertEqual(next_day["logical_date"], "2026-12-17")
        totals = {c["id"]: c["total"] for c in next_day["counters"]}
        self.assertEqual(totals["calories"], 0)
        self.assertEqual(totals[water["id"]], 0)

        # Previous day still preserved
        _, prev_day = self._req("GET", "/api/today?date=2026-12-16")
        prev_totals = {c["id"]: c["total"] for c in prev_day["counters"]}
        self.assertEqual(prev_totals["calories"], 320)
        self.assertEqual(prev_totals[water["id"]], 500)

    def test_weekly_and_daily_tasks_rollover(self) -> None:
        # 2026-12-16 is Wednesday (isoweekday=3), 2026-12-17 is Thursday (isoweekday=4)
        _, sleep_task = self._req(
            "POST",
            "/api/tasks",
            {"title": "Brush teeth", "section": "before_sleep", "repeat_rule": "daily"},
        )
        _, wed_only = self._req(
            "POST",
            "/api/tasks",
            {"title": "Gym", "section": "general", "repeat_rule": "weekly", "repeat_days": [1, 3, 5], "list_name": "Health"},
        )
        _, oneoff = self._req(
            "POST",
            "/api/tasks",
            {"title": "Pack charger", "section": "before_sleep", "is_recurring": False, "priority": 2},
        )
        self._req("POST", f"/api/tasks/{sleep_task['id']}/toggle")
        self._req("POST", f"/api/tasks/{oneoff['id']}/toggle")

        _, wed_today = self._req("GET", "/api/today")
        self.assertEqual({t["id"] for t in wed_today["tasks"]}, {sleep_task["id"], wed_only["id"], oneoff["id"]})

        # Roll over to Thursday 2026-12-17 06:01 local
        self.current_utc = datetime(2026, 12, 17, 4, 1, tzinfo=timezone.utc)
        _, thu_today = self._req("GET", "/api/today")
        # Only daily sleep_task appears on Thursday (wed_only is Mon/Wed/Fri, oneoff was completed)
        self.assertEqual([t["id"] for t in thu_today["tasks"]], [sleep_task["id"]])
        self.assertFalse(thu_today["tasks"][0]["completed"])
        self.assertEqual(thu_today["tasks"][0]["streak"], 1)
        self.assertTrue(all(t["section"] == "general" for t in thu_today["tasks"]))

    def test_subtasks_check_per_day_and_complete_parent(self) -> None:
        _, task = self._req(
            "POST",
            "/api/tasks",
            {"title": "Stretching", "repeat_rule": "daily", "subtasks": ["Pancake", {"title": "Cat-cow"}]},
        )
        self.assertEqual([s["title"] for s in task["subtasks"]], ["Pancake", "Cat-cow"])
        first, second = (s["id"] for s in task["subtasks"])

        status, after_one = self._req("POST", f"/api/subtasks/{first}/toggle")
        self.assertEqual(status, 200)
        self.assertEqual([s["done"] for s in after_one["subtasks"]], [True, False])
        self.assertFalse(after_one["completed"])

        _, after_two = self._req("POST", f"/api/subtasks/{second}/toggle", {"done": True})
        self.assertTrue(after_two["completed"], "checking the last subtask completes the task")

        _, reopened = self._req("POST", f"/api/subtasks/{second}/toggle", {"done": False})
        self.assertFalse(reopened["completed"], "unchecking a fully checked list reopens the task")

        # Editing the list keeps ids (and checks) of subtasks that stay, drops removed ones
        _, edited = self._req(
            "PATCH",
            f"/api/tasks/{task['id']}",
            {"subtasks": [{"id": first, "title": "Pancake (elevated)"}, "Wall angels"]},
        )
        self.assertEqual(edited["subtasks"][0]["id"], first)
        self.assertTrue(edited["subtasks"][0]["done"])
        self.assertEqual([s["title"] for s in edited["subtasks"]], ["Pancake (elevated)", "Wall angels"])

        # Next logical day: checks reset for a recurring task
        self.current_utc = datetime(2026, 12, 17, 4, 1, tzinfo=timezone.utc)
        _, today = self._req("GET", "/api/today")
        self.assertEqual([s["done"] for s in today["tasks"][0]["subtasks"]], [False, False])

        # Subtask add / rename / delete
        _, added = self._req("POST", f"/api/tasks/{task['id']}/subtasks", {"title": "Lat stretch"})
        new_id = added["subtasks"][-1]["id"]
        _, renamed = self._req("PATCH", f"/api/subtasks/{new_id}", {"title": "Lat stretch (door)"})
        self.assertEqual(renamed["subtasks"][-1]["title"], "Lat stretch (door)")
        _, deleted = self._req("DELETE", f"/api/subtasks/{new_id}")
        self.assertEqual(len(deleted["subtasks"]), 2)
        status, _ = self._req("POST", "/api/subtasks/missing/toggle")
        self.assertEqual(status, 404)

    def test_one_off_subtasks_keep_checks_across_days(self) -> None:
        _, task = self._req("POST", "/api/tasks", {"title": "Shopping", "subtasks": ["Razors", "Cream"]})
        self._req("POST", f"/api/subtasks/{task['subtasks'][0]['id']}/toggle")
        self.current_utc = datetime(2026, 12, 17, 4, 1, tzinfo=timezone.utc)
        _, today = self._req("GET", "/api/today")
        shopping = next(t for t in today["tasks"] if t["id"] == task["id"])
        self.assertEqual([s["done"] for s in shopping["subtasks"]], [True, False])

    def test_history_import_streaks(self) -> None:
        # Logical today is Wed 2026-12-16. Mon/Wed/Fri task.
        _, task = self._req("POST", "/api/tasks", {"title": "Gym", "repeat_rule": "weekly", "repeat_days": [1, 3, 5]})
        done = ["2026-11-30", "2026-12-02", "2026-12-04", "2026-12-07", "2026-12-11", "2026-12-12", "2026-12-14"]
        status, with_history = self._req("POST", f"/api/tasks/{task['id']}/history", {"done": done})
        self.assertEqual(status, 200)
        # Missed Wed 12-09 breaks the run; Sat 12-12 is extra credit; today (Wed) isn't over yet
        self.assertEqual(with_history["streak"], 3)
        self.assertEqual(with_history["best_streak"], 4)
        self.assertEqual(with_history["total_done"], 7)
        self.assertEqual(len(with_history["recent"]), 28)
        self.assertTrue(with_history["recent"].endswith("0-11-1--"), with_history["recent"])

        _, toggled = self._req("POST", f"/api/tasks/{task['id']}/toggle")
        self.assertEqual(toggled["streak"], 4)
        self.assertTrue(toggled["recent"].endswith("0-11-1-1"))

        _, oneoff = self._req("POST", "/api/tasks", {"title": "Once"})
        status, _ = self._req("POST", f"/api/tasks/{oneoff['id']}/history", {"done": ["2026-12-01"]})
        self.assertEqual(status, 400)

    def test_v1_database_migration(self) -> None:
        mig_path = os.path.join(self.tmp.name, "legacy.db")
        conn = sqlite3.connect(mig_path)
        conn.executescript(
            """
            CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
            INSERT INTO settings VALUES ('calorie_target', '2300'), ('quick_calories', '[150, 300]');
            CREATE TABLE tasks (
                id TEXT PRIMARY KEY, title TEXT NOT NULL, section TEXT NOT NULL DEFAULT 'general',
                is_recurring INTEGER NOT NULL DEFAULT 0, notes TEXT NOT NULL DEFAULT '',
                due_date TEXT, sort_order INTEGER NOT NULL DEFAULT 0, archived INTEGER NOT NULL DEFAULT 0,
                completed_date TEXT, completed_at TEXT, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            INSERT INTO tasks VALUES ('t1', 'Meds', 'before_sleep', 1, '', NULL, 0, 0, NULL, NULL, '2026-12-16T00:00:00Z', '2026-12-16T00:00:00Z');
            CREATE TABLE calorie_entries (
                id TEXT PRIMARY KEY, logical_date TEXT NOT NULL, kcal INTEGER NOT NULL,
                label TEXT NOT NULL DEFAULT '', logged_at TEXT NOT NULL
            );
            INSERT INTO calorie_entries VALUES ('e1', '2026-12-16', 450, 'Ramen', '2026-12-16T22:00:00Z');
            """
        )
        conn.commit()
        conn.close()

        migrated = DayShiftStore(mig_path, clock=lambda: self.current_utc)
        try:
            snap = migrated.get_today()
            self.assertEqual(snap["counters"][0]["id"], "calories")
            self.assertEqual(snap["counters"][0]["target"], 2300)
            self.assertEqual(snap["counters"][0]["quick_adds"], [150, 300])
            self.assertEqual(snap["counters"][0]["total"], 450)
            self.assertEqual(snap["tasks"][0]["repeat_rule"], "daily")
            self.assertEqual(snap["tasks"][0]["section"], "general")
            self.assertEqual(snap["tasks"][0]["subtasks"], [])
        finally:
            migrated.close()


if __name__ == "__main__":
    unittest.main()
