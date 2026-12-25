#!/usr/bin/env python3
"""Unit & HTTP integration tests for DayShift backend."""

from __future__ import annotations

import json
import os
import sqlite3
import tempfile
import threading
import unittest
from datetime import datetime, timedelta, timezone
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
        self.assertEqual(body["api_version"], 14)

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

    def test_limited_task_availability_and_streak(self) -> None:
        # Logical today is Wed 2026-12-16. At most every 2 days and 3 times in any 7 days.
        status, task = self._req(
            "POST",
            "/api/tasks",
            {"title": "Enema", "repeat_rule": "daily", "min_gap_days": 2, "max_per_week": 3, "time_of_day": "anytime"},
        )
        self.assertEqual(status, 201)
        self.assertEqual((task["time_of_day"], task["min_gap_days"], task["max_per_week"]), ("", 2, 3))
        self._req("POST", f"/api/tasks/{task['id']}/history", {"done": ["2026-12-14"]})

        _, wed = self._req("GET", f"/api/tasks/{task['id']}")
        self.assertTrue(wed["available"])
        self.assertIsNone(wed["available_on"])
        self._req("POST", f"/api/tasks/{task['id']}/toggle")

        # Thu: only 1 day since Wed -> waits until Fri; it is still listed so the app can say when
        _, thu = self._req("GET", "/api/today?date=2026-12-17")
        thu_task = next(t for t in thu["tasks"] if t["id"] == task["id"])
        self.assertFalse(thu_task["available"])
        self.assertEqual(thu_task["available_on"], "2026-12-18")

        # Done Mon, Wed, Fri: Sun is 2 days after Fri but the 4th time in 7 days -> Mon
        self._req("POST", f"/api/tasks/{task['id']}/toggle", {"date": "2026-12-18"})
        _, sun = self._req("GET", f"/api/tasks/{task['id']}?date=2026-12-20")
        self.assertFalse(sun["available"])
        self.assertEqual(sun["available_on"], "2026-12-21")
        # Waiting days are neither done nor missed
        self.assertEqual(sun["streak"], 3)
        self.assertTrue(sun["recent"].endswith("-1-1-1--"), sun["recent"])

        # Allowed again Mon; not done Mon (3 days after Fri) or Tue -> missed, streak broken
        _, wed2 = self._req("GET", f"/api/tasks/{task['id']}?date=2026-12-23")
        self.assertTrue(wed2["available"])
        self.assertEqual(wed2["streak"], 0)
        self.assertEqual(wed2["best_streak"], 3)
        self.assertTrue(wed2["recent"].endswith("1--00-"), wed2["recent"])

    def test_time_of_day_and_limit_validation(self) -> None:
        status, _ = self._req("POST", "/api/tasks", {"title": "Bad", "time_of_day": "night"})
        self.assertEqual(status, 400)
        _, once = self._req("POST", "/api/tasks", {"title": "Once", "min_gap_days": 2, "time_of_day": "Morning"})
        self.assertEqual((once["time_of_day"], once["min_gap_days"]), ("morning", 0))

        _, daily = self._req("POST", "/api/tasks", {"title": "Teeth", "repeat_rule": "daily"})
        self.assertEqual(daily["time_of_day"], "")
        _, patched = self._req("PATCH", f"/api/tasks/{daily['id']}", {"time_of_day": "evening", "max_per_week": 5})
        self.assertEqual((patched["time_of_day"], patched["max_per_week"]), ("evening", 5))
        _, untouched = self._req("PATCH", f"/api/tasks/{daily['id']}", {"title": "Night teeth"})
        self.assertEqual((untouched["time_of_day"], untouched["max_per_week"]), ("evening", 5))
        status, _ = self._req("PATCH", f"/api/tasks/{daily['id']}", {"min_gap_days": 31})
        self.assertEqual(status, 400)
        status, _ = self._req("PATCH", f"/api/tasks/{daily['id']}", {"max_per_week": "x"})
        self.assertEqual(status, 400)

    def test_tick_times_are_marked_rough_with_usual_time_and_log(self) -> None:
        _, task = self._req("POST", "/api/tasks", {"title": "Stretch", "repeat_rule": "daily"})
        tid = task["id"]
        self.assertIsNone(task["ticked_times"]["usual"])
        self.assertTrue(task["ticked_times"]["rough"])
        self.assertIn("not when it was done", task["ticked_times"]["about"])
        # Mon 14:00 and Tue 15:00 Riga, then Wed at 02:30 the next night (still Wednesday's day)
        self.current_utc = datetime(2026, 12, 14, 12, 0, tzinfo=timezone.utc)
        self._req("POST", f"/api/tasks/{tid}/toggle")
        self.current_utc = datetime(2026, 12, 15, 13, 0, tzinfo=timezone.utc)
        _, two = self._req("POST", f"/api/tasks/{tid}/toggle")
        # Two same-day ticks aren't enough for a usual time
        self.assertIsNone(two["ticked_times"]["usual"])
        self.assertEqual(two["ticked_times"]["samples"], 2)
        self.current_utc = datetime(2026, 12, 17, 0, 30, tzinfo=timezone.utc)
        self._req("POST", f"/api/tasks/{tid}/toggle")
        # Back-filled a week ago: counted as done, but it has no real time
        _, done = self._req("POST", f"/api/tasks/{tid}/toggle", {"date": "2026-12-10"})

        # Median of 14:00, 15:00 and 02:30 (late in the day, not early) is 15:00
        self.assertEqual(done["ticked_times"]["usual"], "15:00")
        self.assertEqual(done["ticked_times"]["samples"], 3)
        self.assertEqual(
            done["ticked_times"]["log"],
            [
                {"date": "2026-12-16", "time": "02:30"},
                {"date": "2026-12-15", "time": "15:00"},
                {"date": "2026-12-14", "time": "14:00"},
                {"date": "2026-12-10", "time": None},
            ],
        )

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
            self.assertEqual(snap["logs"], [])
        finally:
            migrated.close()

    def test_quick_logs_crud_rollover_and_summary(self) -> None:
        # Late night at 01:30 Riga -> logical day 2026-12-16
        status, first = self._req(
            "POST",
            "/api/logs",
            {"text": "Obsessed with cosplay hobby, tried makeup", "tag": "cosplay", "duration_min": 45},
        )
        self.assertEqual(status, 201)
        self.assertEqual(first["logical_date"], "2026-12-16")
        self.assertEqual(first["tag"], "cosplay")
        self.assertEqual(first["duration_min"], 45)

        status, second = self._req("POST", "/api/logs", {"text": "Low battery after work"})
        self.assertEqual(status, 201)
        self.assertEqual((second["tag"], second["duration_min"]), ("", 0))

        # Validation
        status, _ = self._req("POST", "/api/logs", {"text": "   "})
        self.assertEqual(status, 400)
        status, _ = self._req("POST", "/api/logs", {"text": "Bad min", "duration_min": -5})
        self.assertEqual(status, 400)

        # Included in /api/today
        _, today = self._req("GET", "/api/today")
        self.assertEqual([e["id"] for e in today["logs"]], [first["id"], second["id"]])

        # Filtering and multi-day query
        _, filtered = self._req("GET", "/api/logs?tag=COSPLAY")
        self.assertEqual([e["id"] for e in filtered["logs"]], [first["id"]])

        self._req("POST", "/api/logs", {"text": "Yesterday note", "date": "2026-12-15"})
        _, recent = self._req("GET", "/api/logs?days=3")
        self.assertEqual(len(recent["logs"]), 3)

        # Edit
        status, edited = self._req(
            "PATCH",
            f"/api/logs/{first['id']}",
            {"text": "Cosplay makeup test", "tag": "hobby", "duration_min": 60},
        )
        self.assertEqual(status, 200)
        self.assertEqual((edited["text"], edited["tag"], edited["duration_min"]), ("Cosplay makeup test", "hobby", 60))

        # Summary includes logs per day
        _, summary = self._req("GET", "/api/summary?days=2")
        by_day = {d["logical_date"]: d for d in summary["days"]}
        self.assertEqual(by_day["2026-12-16"]["logs_count"], 2)
        self.assertEqual(by_day["2026-12-15"]["logs_count"], 1)

        # Delete
        status, deleted = self._req("DELETE", f"/api/logs/{second['id']}")
        self.assertEqual(status, 200)
        self.assertEqual(deleted["deleted"], second["id"])
        status, _ = self._req("DELETE", f"/api/logs/{second['id']}")
        self.assertEqual(status, 404)

    def test_optional_task_duration_recurring_oneoff_and_summary(self) -> None:
        _, rec = self._req("POST", "/api/tasks", {"title": "Room cleaning", "repeat_rule": "daily"})
        rid = rec["id"]
        self.assertEqual(rec["duration_min"], 0)
        self.assertEqual(rec["durations"], {"avg": None, "total": 0, "samples": 0, "log": []})

        # Complete with duration directly (without passing completed=true explicitly)
        status, done1 = self._req("POST", f"/api/tasks/{rid}/toggle", {"date": "2026-12-15", "duration_min": 20})
        self.assertEqual(status, 200)
        self.assertTrue(done1["completed"])
        self.assertEqual(done1["duration_min"], 20)
        self.assertEqual(done1["durations"]["avg"], 20)
        self.assertEqual(done1["durations"]["samples"], 1)

        # Complete today without duration, then attach duration while preserving completed_at
        _, done2 = self._req("POST", f"/api/tasks/{rid}/toggle")
        self.assertTrue(done2["completed"])
        self.assertEqual(done2["duration_min"], 0)
        first_at = done2["completed_at"]

        status, timed2 = self._req("POST", f"/api/tasks/{rid}/toggle", {"completed": True, "duration_min": 30})
        self.assertEqual(status, 200)
        self.assertTrue(timed2["completed"])
        self.assertEqual(timed2["completed_at"], first_at)
        self.assertEqual(timed2["duration_min"], 30)
        self.assertEqual(timed2["durations"]["avg"], 25)
        self.assertEqual(timed2["durations"]["total"], 50)
        self.assertEqual(timed2["durations"]["samples"], 2)
        self.assertEqual(
            timed2["durations"]["log"],
            [
                {"date": "2026-12-16", "duration_min": 30},
                {"date": "2026-12-15", "duration_min": 20},
            ],
        )

        # Clear duration on today's completion (stays completed)
        _, cleared = self._req("POST", f"/api/tasks/{rid}/toggle", {"completed": True, "duration_min": 0})
        self.assertTrue(cleared["completed"])
        self.assertEqual(cleared["duration_min"], 0)
        self.assertEqual(cleared["durations"]["samples"], 1)

        # Re-set today's duration to 35 for summary check
        self._req("POST", f"/api/tasks/{rid}/toggle", {"duration_min": 35})

        # One-off task with duration
        _, oneoff = self._req("POST", "/api/tasks", {"title": "Clean filter", "repeat_rule": "none"})
        oid = oneoff["id"]
        _, o_done = self._req("POST", f"/api/tasks/{oid}/toggle", {"duration_min": 45})
        self.assertTrue(o_done["completed"])
        self.assertEqual(o_done["duration_min"], 45)
        self.assertEqual(o_done["durations"]["avg"], 45)

        # Summary aggregates both recurring and one-off task durations
        _, summary = self._req("GET", "/api/summary?days=2")
        by_day = {d["logical_date"]: d for d in summary["days"]}
        self.assertEqual(by_day["2026-12-15"]["task_duration_min"], 20)
        self.assertEqual(by_day["2026-12-16"]["task_duration_min"], 80)
        self.assertEqual(len(by_day["2026-12-16"]["task_durations"]), 2)

        # Uncompleting resets duration to 0
        _, o_reopen = self._req("POST", f"/api/tasks/{oid}/toggle", {"completed": False})
        self.assertFalse(o_reopen["completed"])
        self.assertEqual(o_reopen["duration_min"], 0)
        self.assertEqual(o_reopen["durations"]["samples"], 0)

        # Validation
        status, _ = self._req("POST", f"/api/tasks/{rid}/toggle", {"duration_min": -1})
        self.assertEqual(status, 400)
        status, _ = self._req("POST", f"/api/tasks/{rid}/toggle", {"duration_min": 1441})
        self.assertEqual(status, 400)

    def test_activity_time_tracking_timer_and_stats(self) -> None:
        # Link a Work counter (min) and a Physical task + Development task
        _, work_c = self._req(
            "POST",
            "/api/counters",
            {"name": "Work", "unit": "min", "target": 180, "quick_adds": [30, 60], "time_category": "work"},
        )
        self.assertEqual(work_c["time_category"], "work")
        _, _ = self._req("POST", f"/api/counters/{work_c['id']}/entries", {"amount": 90, "date": "2026-12-16"})

        _, gym = self._req(
            "POST",
            "/api/tasks",
            {"title": "Workout", "repeat_rule": "daily", "time_category": "physical"},
        )
        self.assertEqual(gym["time_category"], "physical")
        _, _ = self._req("POST", f"/api/tasks/{gym['id']}/toggle", {"date": "2026-12-16", "duration_min": 35})

        # Manual time entries: development (productive), maintenance (productive), personal (NOT productive), leisure
        status, dev_e = self._req(
            "POST", "/api/time", {"category": "development", "duration_min": 45, "note": "MEXT", "date": "2026-12-16"}
        )
        self.assertEqual(status, 201)
        _, maint_e = self._req(
            "POST", "/api/time", {"category": "maintenance", "duration_min": 20, "date": "2026-12-16"}
        )
        _, pers_e = self._req(
            "POST", "/api/time", {"category": "personal", "duration_min": 60, "note": "Side hack", "date": "2026-12-16"}
        )
        _, leis_e = self._req(
            "POST", "/api/time", {"category": "leisure", "duration_min": 120, "note": "Manhwa", "date": "2026-12-16"}
        )
        # Quick log with explicit category (keeping tag free for #obsession/#warmup) automatically feeds time stats
        _, qlog = self._req(
            "POST",
            "/api/logs",
            {"text": "Manhwa", "tag": "warmup", "category": "leisure", "duration_min": 25, "date": "2026-12-16"},
        )
        self.assertEqual(qlog["category"], "leisure")
        self.assertEqual(qlog["tag"], "warmup")

        # Check today breakdown:
        # Productive = work(90) + dev(45) + physical(35) + maintenance(20) = 190
        # Personal = 60 (NOT in productive!)
        # Leisure = 120 + 25 = 145
        # Logged = 190 + 60 + 145 = 395
        _, today = self._req("GET", "/api/today")
        ts = today["time_summary"]
        self.assertEqual(ts["by_category"]["work"], 90)
        self.assertEqual(ts["by_category"]["development"], 45)
        self.assertEqual(ts["by_category"]["physical"], 35)
        self.assertEqual(ts["by_category"]["maintenance"], 20)
        self.assertEqual(ts["by_category"]["personal"], 60)
        self.assertEqual(ts["by_category"]["leisure"], 145)
        self.assertEqual(ts["productive_min"], 190)
        self.assertEqual(ts["personal_min"], 60)
        self.assertEqual(ts["leisure_min"], 145)
        self.assertEqual(ts["logged_min"], 395)
        self.assertEqual(today["time_week_summary"]["productive_min"], 190)
        # Work counter target = 180/d * 7 = 1260 min; gym has default_duration_min=0 -> target_min = 1260
        self.assertEqual(today["time_week_summary"]["target_by_category"]["work"], 1260)
        self.assertEqual(today["time_week_summary"]["target_min"], 1260)
        self.assertEqual(len(today["time_entries"]), 4)

        # Edit and delete a time entry
        _, edited = self._req("PATCH", f"/api/time/{dev_e['id']}", {"duration_min": 50, "note": "MEXT draft"})
        self.assertEqual(edited["duration_min"], 50)
        self.assertEqual(edited["note"], "MEXT draft")
        status, _ = self._req("DELETE", f"/api/time/{maint_e['id']}")
        self.assertEqual(status, 200)

        # Live timer: start leisure, advance clock 40m, switch to work -> auto-logs 40m leisure
        _, started = self._req("POST", "/api/time/timer/start", {"category": "leisure", "note": "Games"})
        self.assertEqual(started["active_timer"]["category"], "leisure")
        self.assertIsNone(started["stopped_entry"])

        self.current_utc = self.current_utc + timedelta(minutes=40)
        _, switched = self._req("POST", "/api/time/timer/start", {"category": "work", "note": "Review"})
        self.assertEqual(switched["active_timer"]["category"], "work")
        self.assertIsNotNone(switched["stopped_entry"])
        self.assertEqual(switched["stopped_entry"]["category"], "leisure")
        self.assertEqual(switched["stopped_entry"]["duration_min"], 40)

        # Advance 15m and stop -> logs 15m work
        self.current_utc = self.current_utc + timedelta(minutes=15)
        _, stopped = self._req("POST", "/api/time/timer/stop", {})
        self.assertIsNone(stopped["active_timer"])
        self.assertEqual(stopped["entry"]["category"], "work")
        self.assertEqual(stopped["entry"]["duration_min"], 15)

        # Multi-day stats endpoint
        _, _ = self._req("POST", "/api/time", {"category": "leisure", "duration_min": 50, "date": "2026-12-15"})
        _, stats = self._req("GET", "/api/time/stats?days=2")
        self.assertEqual(stats["days_count"], 2)
        by_day = {d["logical_date"]: d for d in stats["days"]}
        self.assertEqual(by_day["2026-12-15"]["leisure_min"], 50)
        self.assertEqual(by_day["2026-12-15"]["productive_min"], 0)
        # 2026-12-16: work(90+15) + dev(50) + physical(35) = 190 productive; personal 60; leisure 145+40=185
        self.assertEqual(by_day["2026-12-16"]["productive_min"], 190)
        self.assertEqual(by_day["2026-12-16"]["personal_min"], 60)
        self.assertEqual(by_day["2026-12-16"]["leisure_min"], 185)
        self.assertEqual(stats["totals"]["productive_min"], 190)
        self.assertEqual(stats["totals"]["personal_min"], 60)
        self.assertEqual(stats["totals"]["leisure_min"], 235)
        self.assertEqual(stats["totals"]["logged_min"], 485)

        # Validation
        status, _ = self._req("POST", "/api/time", {"category": "bogus", "duration_min": 10})
        self.assertEqual(status, 400)
        status, _ = self._req("POST", "/api/time", {"category": "work", "duration_min": 0})
        self.assertEqual(status, 400)
        # Keep unused ids referenced cleanly
        self.assertTrue(pers_e["id"] and leis_e["id"])

    def test_evaluation_modes_and_weekly_scorecard(self) -> None:
        # 1) Calories (max, weekly_budget): 6 days at 1500 + 1 spike day at 2000 = 1571 avg -> GOOD
        _, _ = self._req(
            "PATCH",
            "/api/counters/calories",
            {"target": 1500, "direction": "max", "importance": "core", "eval_mode": "weekly_budget"},
        )
        for day_offset, kcal in [(6, 1500), (5, 1500), (4, 1500), (3, 2000), (2, 1500), (1, 1500), (0, 1500)]:
            d = (datetime(2026, 12, 16) - timedelta(days=day_offset)).strftime("%Y-%m-%d")
            self._req("POST", "/api/counters/calories/entries", {"amount": kcal, "date": d})
        _, cal = self._req("GET", "/api/counters/calories")
        self.assertEqual(cal["evaluation"]["status"], "good")
        self.assertEqual(cal["evaluation"]["score"], 100)

        # Now another max counter at 2000 every single day for a week -> BAD
        _, cal_bad = self._req(
            "POST",
            "/api/counters",
            {"name": "BadCal", "unit": "kcal", "target": 1500, "direction": "max", "importance": "core", "eval_mode": "weekly_budget"},
        )
        for day_offset in range(7):
            d = (datetime(2026, 12, 16) - timedelta(days=day_offset)).strftime("%Y-%m-%d")
            self._req("POST", f"/api/counters/{cal_bad['id']}/entries", {"amount": 2000, "date": d})
        _, cal_bad_now = self._req("GET", f"/api/counters/{cal_bad['id']}")
        self.assertEqual(cal_bad_now["evaluation"]["status"], "bad")

        # 2) Drawing (weekly_volume): 3h (180m) on one day + skipping next day -> WARN ("less bad", not green)
        _, art_warn = self._req(
            "POST",
            "/api/tasks",
            {
                "title": "Drawing",
                "repeat_rule": "daily",
                "importance": "standard",
                "eval_mode": "weekly_volume",
                "default_duration_min": 15,
            },
        )
        self._req("POST", f"/api/tasks/{art_warn['id']}/toggle", {"date": "2026-12-14", "duration_min": 180})
        _, art_warn_now = self._req("GET", f"/api/tasks/{art_warn['id']}")
        self.assertEqual(art_warn_now["evaluation"]["status"], "warn")
        self.assertGreaterEqual(art_warn_now["evaluation"]["score"], 50)
        self.assertLess(art_warn_now["evaluation"]["score"], 80)

        # Doing it on both Dec 14 and Dec 15 -> GOOD
        self._req("POST", f"/api/tasks/{art_warn['id']}/toggle", {"date": "2026-12-15", "duration_min": 15})
        _, art_good_now = self._req("GET", f"/api/tasks/{art_warn['id']}")
        self.assertEqual(art_good_now["evaluation"]["status"], "good")
        self.assertEqual(art_good_now["evaluation"]["score"], 100)

        # Drawing 5 mins + skipping 2 days -> BAD
        _, art_bad = self._req(
            "POST",
            "/api/tasks",
            {
                "title": "Sketch",
                "repeat_rule": "daily",
                "importance": "standard",
                "eval_mode": "weekly_volume",
                "weekly_target_min": 180,
            },
        )
        self._req("POST", f"/api/tasks/{art_bad['id']}/toggle", {"date": "2026-12-14", "duration_min": 5})
        _, art_bad_now = self._req("GET", f"/api/tasks/{art_bad['id']}")
        self.assertEqual(art_bad_now["evaluation"]["status"], "bad")

        # Flexible task never hurts score
        _, flex = self._req(
            "POST",
            "/api/tasks",
            {"title": "Room cleaning", "repeat_rule": "daily", "importance": "optional", "eval_mode": "flexible"},
        )
        self.assertEqual(flex["evaluation"]["status"], "flexible")
        self.assertIsNone(flex["evaluation"]["score"])

        # Scorecard endpoint
        status, sc = self._req("GET", "/api/scorecard")
        self.assertEqual(status, 200)
        self.assertIsNotNone(sc["overall_score"])
        self.assertEqual(sc["counts"]["good"], 2)
        self.assertEqual(sc["counts"]["bad"], 2)
        self.assertEqual(sc["counts"]["flexible"], 1)
        # Core items come first, and bad before good within same tier
        self.assertEqual(sc["items"][0]["id"], cal_bad["id"])
        self.assertEqual(sc["items"][1]["id"], "calories")

    def test_default_duration_applied_on_tick(self) -> None:
        _, stretch = self._req(
            "POST",
            "/api/tasks",
            {
                "title": "Morning stretch",
                "repeat_rule": "daily",
                "default_duration_min": 10,
                "time_category": "physical",
            },
        )
        self.assertEqual(stretch["default_duration_min"], 10)
        # Plain 1-tap tick applies default_duration_min automatically and feeds time stats
        _, ticked = self._req("POST", f"/api/tasks/{stretch['id']}/toggle", {})
        self.assertTrue(ticked["completed"])
        self.assertEqual(ticked["duration_min"], 10)
        _, stats = self._req("GET", "/api/time/stats?days=1")
        self.assertEqual(stats["totals"]["by_category"]["physical"], 10)

        # Explicit duration overrides default, and 0 clears it
        _, overridden = self._req("POST", f"/api/tasks/{stretch['id']}/toggle", {"duration_min": 25})
        self.assertEqual(overridden["duration_min"], 25)
        _, cleared = self._req("POST", f"/api/tasks/{stretch['id']}/toggle", {"duration_min": 0})
        self.assertTrue(cleared["completed"])
        self.assertEqual(cleared["duration_min"], 0)

    def test_skip_task_and_clean_subtask_uncheck(self) -> None:
        _, task = self._req(
            "POST",
            "/api/tasks",
            {"title": "Butt training", "repeat_rule": "daily", "subtasks": ["Hip thrust", "Step-down"]},
        )
        tid = task["id"]
        # Check both subtasks -> auto-completes parent
        s1, s2 = task["subtasks"][0]["id"], task["subtasks"][1]["id"]
        self._req("POST", f"/api/subtasks/{s1}/toggle", {"done": True})
        _, done_task = self._req("POST", f"/api/subtasks/{s2}/toggle", {"done": True})
        self.assertTrue(done_task["completed"])
        self.assertTrue(all(s["done"] for s in done_task["subtasks"]))

        # Unchecking parent task cleanly clears its subtasks too
        _, unchecked = self._req("POST", f"/api/tasks/{tid}/toggle", {"completed": False})
        self.assertFalse(unchecked["completed"])
        self.assertFalse(unchecked["skipped"])
        self.assertTrue(all(not s["done"] for s in unchecked["subtasks"]))

        # Marking task skipped (not done) on today and a past day
        _, skipped = self._req("POST", f"/api/tasks/{tid}/skip", {"skipped": True})
        self.assertTrue(skipped["skipped"])
        self.assertFalse(skipped["completed"])
        self.assertTrue(skipped["recent"].endswith("x"))

        # Marking done clears skip
        _, done_again = self._req("POST", f"/api/tasks/{tid}/toggle", {"completed": True})
        self.assertTrue(done_again["completed"])
        self.assertFalse(done_again["skipped"])
        self.assertTrue(done_again["recent"].endswith("1"))

        # Skipping clears completion and shows 'x' for a past day too
        _, skipped_past = self._req("POST", f"/api/tasks/{tid}/skip", {"date": "2026-12-15", "skipped": True})
        self.assertTrue(skipped_past["skipped"])
        _, unskipped = self._req("POST", f"/api/tasks/{tid}/skip", {"date": "2026-12-15", "skipped": False})
        self.assertFalse(unskipped["skipped"])

    def test_editable_time_categories(self) -> None:
        # 6 default categories seeded automatically and included in /api/today & /api/categories
        code, cats_res = self._req("GET", "/api/categories")
        self.assertEqual(code, 200)
        self.assertEqual(len(cats_res["categories"]), 6)

        # Create a custom productive category
        code, created = self._req(
            "POST",
            "/api/categories",
            {
                "name": "Art & Sketch",
                "short_label": "Art",
                "description": "Figure drawing, perspective studies",
                "color_hex": "#A855F7",
                "bucket": "productive",
            },
        )
        self.assertEqual(code, 201)
        self.assertEqual(created["key"], "art_sketch")
        self.assertEqual(created["color_hex"], "#A855F7")
        self.assertTrue(created["is_productive"])

        # Assign a task and log time to the custom category
        _, task = self._req(
            "POST",
            "/api/tasks",
            {
                "title": "Gesture drawing",
                "repeat_rule": "daily",
                "time_category": "art_sketch",
                "eval_mode": "weekly_volume",
                "weekly_target_min": 210,
                "default_duration_min": 30,
            },
        )
        self._req("POST", f"/api/tasks/{task['id']}/toggle", {"completed": True})
        code, entry = self._req(
            "POST",
            "/api/time",
            {"category": "art_sketch", "duration_min": 20, "note": "warmup"},
        )
        self.assertEqual(code, 201)

        _, today = self._req("GET", "/api/today")
        self.assertEqual(len(today["categories"]), 7)
        self.assertEqual(today["time_week_summary"]["by_category"]["art_sketch"], 50)
        self.assertEqual(today["time_week_summary"]["target_by_category"]["art_sketch"], 210)
        self.assertEqual(today["time_week_summary"]["productive_min"], 50)
        self.assertEqual(today["time_week_summary"]["target_min"], 210)

        # Change category bucket to 'personal' and rename/recolor -> moves out of productive automatically
        code, updated = self._req(
            "PATCH",
            "/api/categories/art_sketch",
            {"name": "Hobby Art", "bucket": "personal", "color_hex": "#F97316"},
        )
        self.assertEqual(code, 200)
        self.assertFalse(updated["is_productive"])
        _, today2 = self._req("GET", "/api/today")
        self.assertEqual(today2["time_week_summary"]["productive_min"], 0)
        self.assertEqual(today2["time_week_summary"]["personal_min"], 50)
        self.assertEqual(today2["time_week_summary"]["target_min"], 0)

        # Deleting category clears references cleanly
        code, deleted = self._req("DELETE", "/api/categories/art_sketch")
        self.assertEqual(code, 200)
        self.assertEqual(deleted["deleted"], "art_sketch")
        _, t_after = self._req("GET", f"/api/tasks/{task['id']}")
        self.assertEqual(t_after["time_category"], "")


if __name__ == "__main__":
    unittest.main()
