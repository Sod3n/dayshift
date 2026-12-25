#!/usr/bin/env python3
"""DayShift backend API: custom day-cycle tasks & general numeric counters (stdlib-only)."""

from __future__ import annotations

import hmac
import json
import os
import re
import sqlite3
import threading
import uuid
from dataclasses import dataclass
from datetime import date, datetime, time, timedelta, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Any
from urllib.parse import parse_qs, urlparse
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

DATE_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
# Tasks used to have a separate "before_sleep" section; it was merged into one list (API v3).
# "section" is still accepted from older clients but every task is stored as "general".
VALID_REPEAT_RULES = ("none", "daily", "weekly")
VALID_DIRECTIONS = ("min", "max")
# Where a task sits in the day; "" is "anytime" (not tied to a time of day).
VALID_TIMES_OF_DAY = ("", "morning", "day", "evening")
# Ticks made on their own day that the usual tick time is the median of; entries in the tick log.
USUAL_TIME_SAMPLES = 14
USUAL_TIME_MIN_SAMPLES = 3
DONE_LOG_SIZE = 7
# Sent with every task's ticked_times (and README/AGENTS.md say the same) so that no reader,
# human or agent, takes tick times for when things happen.
TICK_TIMES_ABOUT = (
    "ROUGH. These are the times the task was ticked in the app (completed_at too), not when it "
    "was done: ticks often come hours later or earlier, e.g. a shower taken before sleep ticked "
    "the next morning. Never work out a schedule, routine or time of day from them; time_of_day "
    "is the user's own choice."
)
MAX_BODY_BYTES = 256 * 1024
MAX_SUBTASKS = 50
MAX_LOG_TEXT_LEN = 2000
MAX_LOG_TAG_LEN = 40
MAX_TIME_NOTE_LEN = 200
RECENT_DAYS = 28
API_VERSION = 14
VALID_CATEGORY_BUCKETS = ("productive", "personal", "leisure")
COLOR_HEX_RE = re.compile(r"^#[0-9A-Fa-f]{6}$")
CATEGORY_KEY_RE = re.compile(r"^[a-z0-9][a-z0-9_-]{0,31}$")
# Default seeded activity categories (editable in-app via /api/categories).
DEFAULT_TIME_CATEGORIES: tuple[dict[str, Any], ...] = (
    {
        "key": "work",
        "name": "Work",
        "short_label": "Work",
        "description": "Paid programming, reviewing results",
        "color_hex": "#818CF8",
        "bucket": "productive",
        "sort_order": 0,
    },
    {
        "key": "development",
        "name": "Development",
        "short_label": "Dev",
        "description": "Illustration, MEXT, voice, makeup practice",
        "color_hex": "#34D399",
        "bucket": "productive",
        "sort_order": 10,
    },
    {
        "key": "physical",
        "name": "Physical progress",
        "short_label": "Physical",
        "description": "Exercise, stretching, IPL",
        "color_hex": "#38BDF8",
        "bucket": "productive",
        "sort_order": 20,
    },
    {
        "key": "maintenance",
        "name": "Maintenance",
        "short_label": "Maint",
        "description": "Cleaning, hygiene, household responsibilities",
        "color_hex": "#2DD4BF",
        "bucket": "productive",
        "sort_order": 30,
    },
    {
        "key": "personal",
        "name": "Personal interests",
        "short_label": "Personal",
        "description": "Recreational programming, unrelated research",
        "color_hex": "#FBBF24",
        "bucket": "personal",
        "sort_order": 40,
    },
    {
        "key": "leisure",
        "name": "Leisure",
        "short_label": "Leisure",
        "description": "Games, manhwa, entertainment",
        "color_hex": "#F472B6",
        "bucket": "leisure",
        "sort_order": 50,
    },
)
LEGACY_CATEGORY_ALIASES = {
    "dev": "development",
    "phys": "physical",
    "maint": "maintenance",
}
VALID_IMPORTANCE = ("core", "standard", "optional")
IMPORTANCE_WEIGHT = {"core": 3, "standard": 2, "optional": 1}
VALID_TASK_EVAL_MODES = ("cadence", "weekly_volume", "flexible")
VALID_COUNTER_EVAL_MODES = ("weekly_budget", "daily_strict", "flexible")
# Subtask checks of one-off tasks don't depend on the day: they use this key instead of a date.
ONE_OFF_CHECK_KEY = ""


def format_compact_num(val: int) -> str:
    a = abs(val)
    if a < 1000:
        return str(val)
    sign = "-" if val < 0 else ""
    whole = a // 1000
    tenths = (a % 1000) // 100
    rem = a % 100
    if rem == 0 and tenths == 0:
        return f"{sign}{whole}k"
    if rem == 0 or a >= 10000:
        return f"{sign}{whole}.{tenths}k"
    return f"{sign}{a / 1000:.1f}k"


def format_compact_dur(minutes: int) -> str:
    if minutes <= 0:
        return "0m"
    if minutes < 60:
        return f"{minutes}m"
    h, m = divmod(minutes, 60)
    return f"{h}h" if m == 0 else f"{h}h{m}m"


def utc_now_iso(now: datetime | None = None) -> str:
    dt = now or datetime.now(timezone.utc)
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


def parse_tz(tz_name: str) -> tuple[ZoneInfo, str]:
    try:
        return ZoneInfo(tz_name), tz_name
    except (ZoneInfoNotFoundError, KeyError, ValueError):
        return ZoneInfo("UTC"), "UTC"


@dataclass(frozen=True)
class LogicalDayInfo:
    logical_date: date
    local_now: datetime
    timezone_name: str
    day_start_hour: int
    is_late_night: bool
    next_reset_at: datetime

    @property
    def logical_date_str(self) -> str:
        return self.logical_date.isoformat()


def compute_logical_day(
    now_utc: datetime | None,
    tz_name: str,
    day_start_hour: int,
) -> LogicalDayInfo:
    now = now_utc or datetime.now(timezone.utc)
    if now.tzinfo is None:
        now = now.replace(tzinfo=timezone.utc)
    tz, safe_tz_name = parse_tz(tz_name)
    hour = max(0, min(12, int(day_start_hour)))
    local_now = now.astimezone(tz)
    shifted = local_now - timedelta(hours=hour)
    logical = shifted.date()
    is_late_night = local_now.date() != logical
    next_reset_day = logical + timedelta(days=1)
    next_reset_at = datetime.combine(next_reset_day, time(hour, 0, 0), tzinfo=tz)
    return LogicalDayInfo(
        logical_date=logical,
        local_now=local_now,
        timezone_name=safe_tz_name,
        day_start_hour=hour,
        is_late_night=is_late_night,
        next_reset_at=next_reset_at,
    )


def validate_date_str(value: str | None, field: str = "date") -> str | None:
    if value is None or value == "":
        return None
    if not isinstance(value, str) or not DATE_RE.match(value):
        raise ValueError(f"{field} must be YYYY-MM-DD")
    date.fromisoformat(value)
    return value


def parse_int_list(raw: Any, field: str, min_val: int, max_val: int, max_len: int) -> list[int]:
    if not isinstance(raw, list) or not raw or len(raw) > max_len:
        raise ValueError(f"{field} must be a list of 1..{max_len} integers")
    out: list[int] = []
    for item in raw:
        if not isinstance(item, int) or isinstance(item, bool) or not (min_val <= item <= max_val):
            raise ValueError(f"{field} values must be integers between {min_val} and {max_val}")
        out.append(item)
    return out


class DayShiftStore:
    def __init__(
        self,
        db_path: str,
        default_tz: str = "Europe/Riga",
        default_day_start: int = 6,
        clock: Any = None,
    ) -> None:
        self.db_path = db_path
        self.default_tz = default_tz
        self.default_day_start = max(0, min(12, int(default_day_start)))
        self._clock = clock or (lambda: datetime.now(timezone.utc))
        self._lock = threading.RLock()
        db_dir = os.path.dirname(os.path.abspath(db_path))
        if db_dir:
            os.makedirs(db_dir, exist_ok=True)
        self._conn = sqlite3.connect(db_path, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL")
            self._conn.execute("PRAGMA foreign_keys=ON")
            self._init_schema()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def _now(self) -> datetime:
        dt = self._clock()
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return dt

    def _table_columns(self, table: str) -> set[str]:
        return {r["name"] for r in self._conn.execute(f"PRAGMA table_info({table})").fetchall()}

    def _table_exists(self, table: str) -> bool:
        row = self._conn.execute(
            "SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", (table,)
        ).fetchone()
        return row is not None

    def _init_schema(self) -> None:
        self._conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS settings (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS tasks (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                section TEXT NOT NULL DEFAULT 'general' CHECK(section IN ('general', 'before_sleep')),
                is_recurring INTEGER NOT NULL DEFAULT 0 CHECK(is_recurring IN (0, 1)),
                repeat_rule TEXT NOT NULL DEFAULT 'none' CHECK(repeat_rule IN ('none', 'daily', 'weekly')),
                repeat_days TEXT NOT NULL DEFAULT '[]',
                list_name TEXT NOT NULL DEFAULT '',
                priority INTEGER NOT NULL DEFAULT 0 CHECK(priority BETWEEN 0 AND 3),
                time_of_day TEXT NOT NULL DEFAULT '',
                min_gap_days INTEGER NOT NULL DEFAULT 0,
                max_per_week INTEGER NOT NULL DEFAULT 0,
                notes TEXT NOT NULL DEFAULT '',
                due_date TEXT,
                sort_order INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0 CHECK(archived IN (0, 1)),
                completed_date TEXT,
                completed_at TEXT,
                skipped_date TEXT,
                duration_min INTEGER NOT NULL DEFAULT 0,
                default_duration_min INTEGER NOT NULL DEFAULT 0,
                time_category TEXT NOT NULL DEFAULT '',
                importance TEXT NOT NULL DEFAULT 'standard',
                eval_mode TEXT NOT NULL DEFAULT 'cadence',
                weekly_target_min INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS task_completions (
                task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
                logical_date TEXT NOT NULL,
                completed_at TEXT NOT NULL,
                duration_min INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (task_id, logical_date)
            );

            CREATE INDEX IF NOT EXISTS idx_completions_date ON task_completions(logical_date);

            CREATE TABLE IF NOT EXISTS task_skips (
                task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
                logical_date TEXT NOT NULL,
                skipped_at TEXT NOT NULL,
                PRIMARY KEY (task_id, logical_date)
            );

            CREATE INDEX IF NOT EXISTS idx_skips_date ON task_skips(logical_date);

            CREATE TABLE IF NOT EXISTS task_subtasks (
                id TEXT PRIMARY KEY,
                task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
                title TEXT NOT NULL,
                sort_order INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_subtasks_task ON task_subtasks(task_id, sort_order);

            -- logical_date is the day for recurring tasks, '' for one-off tasks
            CREATE TABLE IF NOT EXISTS subtask_checks (
                subtask_id TEXT NOT NULL REFERENCES task_subtasks(id) ON DELETE CASCADE,
                logical_date TEXT NOT NULL,
                checked_at TEXT NOT NULL,
                PRIMARY KEY (subtask_id, logical_date)
            );

            CREATE TABLE IF NOT EXISTS counters (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                unit TEXT NOT NULL DEFAULT '',
                target INTEGER NOT NULL DEFAULT 0,
                direction TEXT NOT NULL DEFAULT 'min' CHECK(direction IN ('min', 'max')),
                quick_adds TEXT NOT NULL DEFAULT '[1, 5, 10]',
                pinned INTEGER NOT NULL DEFAULT 1 CHECK(pinned IN (0, 1)),
                sort_order INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0 CHECK(archived IN (0, 1)),
                time_category TEXT NOT NULL DEFAULT '',
                importance TEXT NOT NULL DEFAULT 'standard',
                eval_mode TEXT NOT NULL DEFAULT 'weekly_budget',
                weekly_target INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS counter_entries (
                id TEXT PRIMARY KEY,
                counter_id TEXT NOT NULL REFERENCES counters(id) ON DELETE CASCADE,
                logical_date TEXT NOT NULL,
                amount INTEGER NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                logged_at TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_counter_entries_lookup
                ON counter_entries(counter_id, logical_date);

            CREATE TABLE IF NOT EXISTS day_logs (
                id TEXT PRIMARY KEY,
                logical_date TEXT NOT NULL,
                text TEXT NOT NULL,
                tag TEXT NOT NULL DEFAULT '',
                category TEXT NOT NULL DEFAULT '',
                duration_min INTEGER NOT NULL DEFAULT 0,
                logged_at TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_day_logs_date
                ON day_logs(logical_date, logged_at);

            CREATE TABLE IF NOT EXISTS time_categories (
                key TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                short_label TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                color_hex TEXT NOT NULL DEFAULT '#818CF8',
                bucket TEXT NOT NULL DEFAULT 'productive' CHECK(bucket IN ('productive','personal','leisure')),
                sort_order INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS time_entries (
                id TEXT PRIMARY KEY,
                logical_date TEXT NOT NULL,
                category TEXT NOT NULL,
                duration_min INTEGER NOT NULL CHECK(duration_min > 0 AND duration_min <= 1440),
                note TEXT NOT NULL DEFAULT '',
                logged_at TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_time_entries_date
                ON time_entries(logical_date, logged_at);
            """
        )

        # v1.8: seed editable time_categories once and drop legacy hardcoded CHECK on time_entries
        seeded = self._conn.execute(
            "SELECT value FROM settings WHERE key = 'categories_seeded'"
        ).fetchone()
        if not seeded:
            now_seed = utc_now_iso(self._now())
            for cat in DEFAULT_TIME_CATEGORIES:
                self._conn.execute(
                    """
                    INSERT OR IGNORE INTO time_categories
                        (key, name, short_label, description, color_hex, bucket, sort_order, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    (
                        cat["key"],
                        cat["name"],
                        cat["short_label"],
                        cat["description"],
                        cat["color_hex"],
                        cat["bucket"],
                        cat["sort_order"],
                        now_seed,
                        now_seed,
                    ),
                )
            self._conn.execute("INSERT INTO settings (key, value) VALUES ('categories_seeded', '1')")

        te_sql_row = self._conn.execute(
            "SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'time_entries'"
        ).fetchone()
        if te_sql_row and "CHECK(category IN" in (te_sql_row["sql"] or ""):
            self._conn.executescript(
                """
                CREATE TABLE time_entries_v14 (
                    id TEXT PRIMARY KEY,
                    logical_date TEXT NOT NULL,
                    category TEXT NOT NULL,
                    duration_min INTEGER NOT NULL CHECK(duration_min > 0 AND duration_min <= 1440),
                    note TEXT NOT NULL DEFAULT '',
                    logged_at TEXT NOT NULL
                );
                INSERT INTO time_entries_v14 (id, logical_date, category, duration_min, note, logged_at)
                SELECT id, logical_date, category, duration_min, note, logged_at FROM time_entries;
                DROP TABLE time_entries;
                ALTER TABLE time_entries_v14 RENAME TO time_entries;
                CREATE INDEX IF NOT EXISTS idx_time_entries_date
                    ON time_entries(logical_date, logged_at);
                """
            )

        # Forward-migrate v1.0.0 tasks columns if upgrading an existing database
        cols = self._table_columns("tasks")
        if "repeat_rule" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN repeat_rule TEXT NOT NULL DEFAULT 'none'")
            self._conn.execute("UPDATE tasks SET repeat_rule = 'daily' WHERE is_recurring = 1")
        if "repeat_days" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN repeat_days TEXT NOT NULL DEFAULT '[]'")
        if "list_name" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN list_name TEXT NOT NULL DEFAULT ''")
        if "priority" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN priority INTEGER NOT NULL DEFAULT 0")
        # v1.2: time-of-day groups and availability limits (min days between, max per 7 days)
        if "time_of_day" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN time_of_day TEXT NOT NULL DEFAULT ''")
        if "min_gap_days" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN min_gap_days INTEGER NOT NULL DEFAULT 0")
        if "max_per_week" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN max_per_week INTEGER NOT NULL DEFAULT 0")
        # v1.4: optional per-task completion duration in minutes (0 = not logged)
        if "duration_min" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN duration_min INTEGER NOT NULL DEFAULT 0")
        if "default_duration_min" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN default_duration_min INTEGER NOT NULL DEFAULT 0")
        if "skipped_date" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN skipped_date TEXT")
        # v1.5: optional activity time category on tasks and counters
        if "time_category" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN time_category TEXT NOT NULL DEFAULT ''")
        # v1.6: importance tier & rolling 7-day evaluation mode
        if "importance" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN importance TEXT NOT NULL DEFAULT 'standard'")
        if "eval_mode" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN eval_mode TEXT NOT NULL DEFAULT 'cadence'")
        if "weekly_target_min" not in cols:
            self._conn.execute("ALTER TABLE tasks ADD COLUMN weekly_target_min INTEGER NOT NULL DEFAULT 0")
        counter_cols = self._table_columns("counters")
        if "time_category" not in counter_cols:
            self._conn.execute("ALTER TABLE counters ADD COLUMN time_category TEXT NOT NULL DEFAULT ''")
        if "importance" not in counter_cols:
            self._conn.execute("ALTER TABLE counters ADD COLUMN importance TEXT NOT NULL DEFAULT 'standard'")
        if "eval_mode" not in counter_cols:
            self._conn.execute("ALTER TABLE counters ADD COLUMN eval_mode TEXT NOT NULL DEFAULT 'weekly_budget'")
        if "weekly_target" not in counter_cols:
            self._conn.execute("ALTER TABLE counters ADD COLUMN weekly_target INTEGER NOT NULL DEFAULT 0")
        comp_cols = self._table_columns("task_completions")
        if "duration_min" not in comp_cols:
            self._conn.execute("ALTER TABLE task_completions ADD COLUMN duration_min INTEGER NOT NULL DEFAULT 0")
        log_cols = self._table_columns("day_logs")
        if "category" not in log_cols:
            self._conn.execute("ALTER TABLE day_logs ADD COLUMN category TEXT NOT NULL DEFAULT ''")

        # Merge the old "before_sleep" section into the single task list, once:
        # renumber sort_order so former before-sleep tasks come after the others.
        merged = self._conn.execute(
            "SELECT value FROM settings WHERE key = 'sections_merged'"
        ).fetchone()
        if not merged:
            rows = self._conn.execute(
                """
                SELECT id FROM tasks
                ORDER BY CASE section WHEN 'before_sleep' THEN 1 ELSE 0 END, sort_order, created_at
                """
            ).fetchall()
            for rank, r in enumerate(rows):
                self._conn.execute(
                    "UPDATE tasks SET section = 'general', sort_order = ? WHERE id = ?",
                    (rank * 10, r["id"]),
                )
            self._conn.execute("INSERT INTO settings (key, value) VALUES ('sections_merged', '1')")

        defaults = {
            "day_start_hour": str(self.default_day_start),
            "timezone": self.default_tz,
        }
        for key, val in defaults.items():
            self._conn.execute(
                "INSERT OR IGNORE INTO settings (key, value) VALUES (?, ?)",
                (key, val),
            )

        # Migrate legacy calorie_entries / seed default Calories counter once
        seeded = self._conn.execute(
            "SELECT value FROM settings WHERE key = 'counters_initialized'"
        ).fetchone()
        if not seeded:
            now_iso = utc_now_iso(self._now())
            old_settings = dict(self._conn.execute("SELECT key, value FROM settings").fetchall())
            cal_target = int(old_settings.get("calorie_target", "2000"))
            quick_cal = old_settings.get("quick_calories", json.dumps([100, 200, 350, 500]))
            self._conn.execute(
                """
                INSERT OR IGNORE INTO counters
                    (id, name, unit, target, direction, quick_adds, pinned, sort_order, archived, created_at, updated_at)
                VALUES ('calories', 'Calories', 'kcal', ?, 'max', ?, 1, 0, 0, ?, ?)
                """,
                (cal_target, quick_cal, now_iso, now_iso),
            )
            if self._table_exists("calorie_entries"):
                old_rows = self._conn.execute(
                    "SELECT id, logical_date, kcal, label, logged_at FROM calorie_entries"
                ).fetchall()
                for r in old_rows:
                    self._conn.execute(
                        """
                        INSERT OR IGNORE INTO counter_entries (id, counter_id, logical_date, amount, label, logged_at)
                        VALUES (?, 'calories', ?, ?, ?, ?)
                        """,
                        (r["id"], r["logical_date"], r["kcal"], r["label"], r["logged_at"]),
                    )
            self._conn.execute(
                "INSERT INTO settings (key, value) VALUES ('counters_initialized', '1')"
            )

        self._conn.commit()

    def get_settings(self) -> dict[str, Any]:
        with self._lock:
            rows = dict(self._conn.execute("SELECT key, value FROM settings").fetchall())
        return {
            "day_start_hour": max(0, min(12, int(rows.get("day_start_hour", self.default_day_start)))),
            "timezone": parse_tz(rows.get("timezone", self.default_tz))[1],
        }

    def update_settings(self, patch: dict[str, Any]) -> dict[str, Any]:
        updates: dict[str, str] = {}
        if "day_start_hour" in patch:
            h = patch["day_start_hour"]
            if not isinstance(h, int) or isinstance(h, bool) or not (0 <= h <= 12):
                raise ValueError("day_start_hour must be an integer between 0 and 12")
            updates["day_start_hour"] = str(h)
        if "timezone" in patch:
            tz_name = patch["timezone"]
            if not isinstance(tz_name, str) or not tz_name.strip():
                raise ValueError("timezone must be a non-empty IANA timezone name")
            try:
                ZoneInfo(tz_name.strip())
            except (ZoneInfoNotFoundError, KeyError, ValueError) as exc:
                raise ValueError(f"unknown timezone: {tz_name}") from exc
            updates["timezone"] = tz_name.strip()

        with self._lock:
            for key, val in updates.items():
                self._conn.execute(
                    "INSERT INTO settings (key, value) VALUES (?, ?) "
                    "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                    (key, val),
                )
            self._conn.commit()
        return self.get_settings()

    def current_day_info(self) -> LogicalDayInfo:
        s = self.get_settings()
        return compute_logical_day(self._now(), s["timezone"], s["day_start_hour"])

    def _task_scheduled_on(self, repeat_rule: str, repeat_days: list[int], target: date) -> bool:
        if repeat_rule == "daily":
            return True
        if repeat_rule == "weekly":
            return target.isoweekday() in (repeat_days or [1, 2, 3, 4, 5, 6, 7])
        return False

    @staticmethod
    def _available_on(done: set[date], day: date, min_gap: int, max_week: int) -> bool:
        """Whether a task with limits may be done on day, given the days it was done before it.

        min_gap: days that must pass since the last time (2 = done Mon, again from Wed).
        max_week: at most this many times in any 7 days, day included.
        """
        before = [d for d in done if d < day]
        if min_gap > 0 and before and (day - max(before)).days < min_gap:
            return False
        if max_week > 0 and sum(1 for d in before if (day - d).days <= 6) >= max_week:
            return False
        return True

    @staticmethod
    def _limit_slack(min_gap: int, max_week: int) -> int:
        """Most days between two completions that still keep a limited task on track:
        min_gap 2 and max 3 a week means every 2-3 days, so 3."""
        slack = min_gap + 1 if min_gap > 0 else 1
        if max_week > 0:
            slack = max(slack, -(-7 // max_week))
        return slack

    def _task_stats(self, row: sqlite3.Row, ref_date: date) -> dict[str, Any]:
        """Streaks, availability and done times of a recurring task as seen on ref_date.

        A streak counts done days in a row; a missed day breaks it, other days don't.
        ref_date itself never breaks the streak (the day isn't over). recent has RECENT_DAYS
        chars ending at ref_date: 1 done, 0 missed, - anything else.

        Missed means scheduled and not done. A task with limits (min_gap_days, max_per_week)
        is optional while it is allowed, so a day only counts as missed once it is allowed
        and the last completion is at least _limit_slack days back (it became overdue).
        """
        task_id = row["id"]
        rule = row["repeat_rule"]
        rdays = self._parse_repeat_days(row["repeat_days"])
        min_gap = row["min_gap_days"]
        max_week = row["max_per_week"]
        limited = min_gap > 0 or max_week > 0
        created_on = date.fromisoformat(row["created_at"][:10])

        rows = self._conn.execute(
            "SELECT logical_date, completed_at, duration_min FROM task_completions WHERE task_id = ? ORDER BY logical_date DESC",
            (task_id,),
        ).fetchall()
        skip_rows = self._conn.execute(
            "SELECT logical_date FROM task_skips WHERE task_id = ?",
            (task_id,),
        ).fetchall()
        skip_dates = {date.fromisoformat(r["logical_date"]) for r in skip_rows}
        all_dates = {date.fromisoformat(r["logical_date"]) for r in rows}
        dates = {d for d in all_dates if d <= ref_date}
        start = min([created_on, *dates]) if dates else created_on
        one_day = timedelta(days=1)
        slack = self._limit_slack(min_gap, max_week)

        def missed(d: date) -> bool:
            if d in dates or not self._task_scheduled_on(rule, rdays, d):
                return False
            if not limited:
                return True
            if not self._available_on(all_dates, d, min_gap, max_week):
                return False
            last = max((x for x in dates if x < d), default=None)
            return last is not None and (d - last).days >= slack

        streak = 0
        cursor = ref_date if ref_date in dates else ref_date - one_day
        while cursor >= start:
            if cursor in dates:
                streak += 1
            elif missed(cursor):
                break
            cursor -= one_day

        best = run = 0
        cursor = start
        while cursor < ref_date:
            if cursor in dates:
                run += 1
                best = max(best, run)
            elif missed(cursor):
                run = 0
            cursor += one_day
        best = max(best, streak)

        recent = []
        for offset in range(RECENT_DAYS - 1, -1, -1):
            d = ref_date - timedelta(days=offset)
            if d in dates:
                recent.append("1")
            elif d in skip_dates:
                recent.append("x")
            elif d < start or d == ref_date or not missed(d):
                recent.append("-")
            else:
                recent.append("0")

        available = True
        available_on = None
        if limited and ref_date not in all_dates:
            available = self._available_on(all_dates, ref_date, min_gap, max_week)
            if not available:
                for ahead in range(1, 15):
                    nxt = ref_date + timedelta(days=ahead)
                    if self._available_on(all_dates, nxt, min_gap, max_week):
                        available_on = nxt.isoformat()
                        break

        usual_time, samples, tick_log = self._done_times(rows)
        return {
            "streak": streak,
            "best_streak": best,
            "total_done": len(all_dates),
            "recent": "".join(recent),
            "available": available,
            "available_on": available_on,
            "ticked_times": self._ticked_times(usual_time, samples, tick_log),
            "durations": self._duration_stats(rows),
        }

    @staticmethod
    def _duration_stats(rows: list[sqlite3.Row]) -> dict[str, Any]:
        """Optional logged durations (minutes) across completions of a recurring task."""
        timed = [(r["logical_date"], int(r["duration_min"] or 0)) for r in rows if int(r["duration_min"] or 0) > 0]
        if not timed:
            return {"avg": None, "total": 0, "samples": 0, "log": []}
        total = sum(m for _, m in timed)
        samples = len(timed)
        return {
            "avg": round(total / samples),
            "total": total,
            "samples": samples,
            "log": [{"date": d, "duration_min": m} for d, m in timed[:DONE_LOG_SIZE]],
        }

    @staticmethod
    def _ticked_times(usual: str | None, samples: int, log: list[dict[str, Any]]) -> dict[str, Any]:
        return {"rough": True, "about": TICK_TIMES_ABOUT, "usual": usual, "samples": samples, "log": log}

    def _done_times(self, rows: list[sqlite3.Row]) -> tuple[str | None, int, list[dict[str, Any]]]:
        """When a task gets ticked (rough, see TICK_TIMES_ABOUT): the median local time of its
        latest ticks, and a log of the last few. Rows are (logical_date, completed_at), newest
        first. A tick made on another day (back-filled, imported or ticked ahead) has no time
        for its day at all: it is left out of the median and shows time None in the log."""
        settings = self.get_settings()
        tz = ZoneInfo(settings["timezone"])
        day_start = settings["day_start_hour"]
        minutes: list[float] = []
        log: list[dict[str, Any]] = []
        for r in rows:
            day = date.fromisoformat(r["logical_date"])
            try:
                at = datetime.fromisoformat(r["completed_at"].replace("Z", "+00:00")).astimezone(tz)
            except ValueError:
                continue
            offset = (at - datetime.combine(day, time(day_start), tz)).total_seconds() / 60
            same_day = 0 <= offset < 24 * 60
            if len(log) < DONE_LOG_SIZE:
                log.append({"date": day.isoformat(), "time": at.strftime("%H:%M") if same_day else None})
            if same_day and len(minutes) < USUAL_TIME_SAMPLES:
                minutes.append(offset)
            if len(log) >= DONE_LOG_SIZE and len(minutes) >= USUAL_TIME_SAMPLES:
                break
        # Too few to say: with two, the middle of 14:00 and 03:00 is a time it was never done
        if len(minutes) < USUAL_TIME_MIN_SAMPLES:
            return None, len(minutes), log
        minutes.sort()
        mid = len(minutes) // 2
        median = minutes[mid] if len(minutes) % 2 else (minutes[mid - 1] + minutes[mid]) / 2
        usual = datetime.combine(date(2000, 1, 1), time(day_start)) + timedelta(minutes=round(median))
        return usual.strftime("%H:%M"), len(minutes), log

    def _subtasks_for(self, task_id: str, check_key: str) -> list[dict[str, Any]]:
        rows = self._conn.execute(
            """
            SELECT s.id, s.title, s.sort_order, c.checked_at
            FROM task_subtasks s
            LEFT JOIN subtask_checks c ON c.subtask_id = s.id AND c.logical_date = ?
            WHERE s.task_id = ?
            ORDER BY s.sort_order, s.created_at
            """,
            (check_key, task_id),
        ).fetchall()
        return [
            {"id": r["id"], "title": r["title"], "sort_order": r["sort_order"], "done": r["checked_at"] is not None}
            for r in rows
        ]

    def _parse_repeat_days(self, raw: str) -> list[int]:
        try:
            arr = json.loads(raw)
            if isinstance(arr, list):
                return sorted({int(x) for x in arr if isinstance(x, int) and 1 <= x <= 7})
        except (ValueError, TypeError):
            pass
        return []

    def _scheduled_days_per_week(self, row: sqlite3.Row) -> int:
        max_w = int(row["max_per_week"] or 0)
        min_g = int(row["min_gap_days"] or 0)
        if max_w > 0:
            return max_w
        if min_g > 0:
            return max(1, 7 // (min_g + 1))
        if row["repeat_rule"] == "daily":
            return 7
        rdays = self._parse_repeat_days(row["repeat_days"])
        return len(rdays) if rdays else 7

    def _evaluate_task(self, row: sqlite3.Row, target_date: date, today_date: date) -> dict[str, Any]:
        """Rolling 7-day evaluation of a task based on its eval_mode (cadence / weekly_volume / flexible)."""
        importance = row["importance"] if row["importance"] in VALID_IMPORTANCE else "standard"
        mode = row["eval_mode"] if row["eval_mode"] in VALID_TASK_EVAL_MODES else "cadence"
        weekly_target_min = int(row["weekly_target_min"] or 0)
        rule = row["repeat_rule"]
        if rule == "none":
            return {
                "importance": importance,
                "mode": "flexible",
                "status": "flexible",
                "score": None,
                "label": "",
                "detail": "One-off task",
                "actual_7d": 0,
                "target_7d": 0,
            }

        win_7_start = target_date - timedelta(days=6)
        created_on = date.fromisoformat(row["created_at"][:10])
        comp_rows = self._conn.execute(
            "SELECT logical_date, duration_min FROM task_completions "
            "WHERE task_id = ? AND logical_date BETWEEN ? AND ?",
            (row["id"], win_7_start.isoformat(), target_date.isoformat()),
        ).fetchall()
        done_dates = {date.fromisoformat(r["logical_date"]) for r in comp_rows}
        earliest_done = min(done_dates) if done_dates else created_on
        eff_created = min(created_on, earliest_done)
        win_start = max(win_7_start, eff_created)
        active_days = max(1, (target_date - win_start).days + 1)

        total_min = sum(int(r["duration_min"] or 0) for r in comp_rows)
        sessions = len(comp_rows)

        if mode == "flexible":
            label = f"7d: {format_compact_dur(total_min)}" if total_min > 0 else f"7d: {sessions}x"
            detail = (
                f"{total_min} min across {sessions} session{'s' if sessions != 1 else ''} in {active_days}d"
                if total_min > 0
                else f"Done {sessions} time{'s' if sessions != 1 else ''} in {active_days}d (low-guilt)"
            )
            return {
                "importance": importance,
                "mode": mode,
                "status": "flexible",
                "score": None,
                "label": label,
                "detail": detail,
                "actual_7d": total_min if total_min > 0 else sessions,
                "target_7d": 0,
            }

        # Count expected scheduled days in the rolling window (don't penalize today before day ends)
        rdays = self._parse_repeat_days(row["repeat_days"])
        min_gap = int(row["min_gap_days"] or 0)
        max_week = int(row["max_per_week"] or 0)
        if min_gap > 0 or max_week > 0:
            raw_exp = max_week if max_week > 0 else max(1, 7 // (min_gap + 1))
            expected = max(1, round(raw_exp * active_days / 7.0))
        else:
            expected = 0
            cur = win_start
            while cur <= target_date:
                if self._task_scheduled_on(rule, rdays, cur):
                    if cur == today_date and cur not in done_dates:
                        pass  # Don't penalize today before the day ends
                    else:
                        expected += 1
                cur += timedelta(days=1)

        if mode == "weekly_volume":
            # Derive weekly target from schedule * default_duration_min unless explicitly overridden
            default_dur = int(row["default_duration_min"] or 0)
            per_wk = self._scheduled_days_per_week(row)
            if weekly_target_min > 0:
                raw_target = weekly_target_min
            elif default_dur > 0:
                raw_target = per_wk * default_dur
            else:
                raw_target = 60
            eff_target = max(15, round(raw_target * active_days / 7.0)) if active_days < 7 else raw_target
            vol_score = min(100, round(total_min * 100 / eff_target))
            if expected == 0:
                cadence_score = 100
            else:
                cadence_score = min(100, round(sessions * 100 / expected))
            # Blend volume (60%) + consistency (40%); skipping many days caps score below "good"
            # so a big session + skipped days is amber ("less bad"), while 5m + skipped days is red ("bad").
            score = round(0.6 * vol_score + 0.4 * cadence_score)
            if expected >= 2 and cadence_score < 60:
                score = min(score, 79)
            status = "good" if score >= 80 else ("warn" if score >= 50 else "bad")
            days_part = f"{sessions}/{expected}d" if expected > 0 else f"{sessions}d"
            return {
                "importance": importance,
                "mode": mode,
                "status": status,
                "score": score,
                "label": f"7d: {format_compact_dur(total_min)}/{format_compact_dur(eff_target)} · {days_part}",
                "detail": f"{total_min}/{eff_target} min · {days_part} over {active_days}d",
                "actual_7d": total_min,
                "target_7d": eff_target,
            }

        # cadence mode
        if expected == 0:
            return {
                "importance": importance,
                "mode": mode,
                "status": "good",
                "score": 100,
                "label": "Due today",
                "detail": f"Done {sessions}x so far (scheduled today)",
                "actual_7d": sessions,
                "target_7d": 1,
            }

        score = min(100, round(sessions * 100 / expected))
        status = "good" if score >= 80 else ("warn" if score >= 50 else "bad")
        return {
            "importance": importance,
            "mode": mode,
            "status": status,
            "score": score,
            "label": f"7d: {sessions}/{expected}",
            "detail": f"{sessions}/{expected} scheduled day{'s' if expected != 1 else ''} over {active_days}d",
            "actual_7d": sessions,
            "target_7d": expected,
        }

    def _evaluate_counter(self, row: sqlite3.Row, target_date: date, today_date: date) -> dict[str, Any]:
        """Rolling 7-day evaluation of a counter based on eval_mode (weekly_budget / daily_strict / flexible)."""
        importance = row["importance"] if row["importance"] in VALID_IMPORTANCE else "standard"
        mode = row["eval_mode"] if row["eval_mode"] in VALID_COUNTER_EVAL_MODES else "weekly_budget"
        target = int(row["target"] or 0)
        weekly_target = int(row["weekly_target"] or 0)
        direction = row["direction"]
        unit = row["unit"]
        unit_sfx = f" {unit}" if unit else ""

        win_7_start = target_date - timedelta(days=6)
        created_on = date.fromisoformat(row["created_at"][:10])
        sum_rows = self._conn.execute(
            "SELECT logical_date, COALESCE(SUM(amount), 0) AS total FROM counter_entries "
            "WHERE counter_id = ? AND logical_date BETWEEN ? AND ? GROUP BY logical_date",
            (row["id"], win_7_start.isoformat(), target_date.isoformat()),
        ).fetchall()
        day_totals = {date.fromisoformat(r["logical_date"]): int(r["total"]) for r in sum_rows}
        earliest_log = min(day_totals.keys()) if day_totals else created_on
        eff_created = min(created_on, earliest_log)
        win_start = max(win_7_start, eff_created)
        active_days = max(1, (target_date - win_start).days + 1)

        positive_days = [d for d, tot in day_totals.items() if d >= win_start and tot > 0]
        total_7d = sum(tot for d, tot in day_totals.items() if d >= win_start)
        logged_days = len(positive_days)

        if mode == "flexible" or (target <= 0 and weekly_target <= 0):
            label = f"7d: {logged_days}d" if logged_days > 0 else "Flexible"
            detail = f"Logged on {logged_days}/{active_days}d (total {total_7d}{unit_sfx})"
            return {
                "importance": importance,
                "mode": "flexible",
                "status": "flexible",
                "score": None,
                "label": label,
                "detail": detail,
                "actual_7d": total_7d,
                "target_7d": 0,
            }

        if mode == "weekly_budget":
            if direction == "max":
                # Average only over days that actually have logged entries (excluding today if empty)
                eval_days = [d for d in positive_days if not (d == today_date and day_totals.get(d, 0) <= 0)]
                if not eval_days:
                    return {
                        "importance": importance,
                        "mode": mode,
                        "status": "flexible",
                        "score": None,
                        "label": "No 7d logs",
                        "detail": "Log entries to score 7-day average",
                        "actual_7d": 0,
                        "target_7d": target,
                    }
                avg_day = round(sum(day_totals[d] for d in eval_days) / len(eval_days))
                eff_cap = target if target > 0 else max(1, round(weekly_target / 7.0))
                ratio = avg_day / float(eff_cap)
                if ratio <= 1.05:
                    status, score = "good", 100
                elif ratio <= 1.15:
                    status = "warn"
                    score = max(55, round(100 - (ratio - 1.05) * 400))
                else:
                    status = "bad"
                    score = max(0, round(55 - (ratio - 1.15) * 180))
                return {
                    "importance": importance,
                    "mode": mode,
                    "status": status,
                    "score": score,
                    "label": f"7d avg: {format_compact_num(avg_day)}/{format_compact_num(eff_cap)}",
                    "detail": f"Avg {avg_day}/{eff_cap}{unit_sfx} across {len(eval_days)} logged day{'s' if len(eval_days) != 1 else ''}",
                    "actual_7d": avg_day,
                    "target_7d": eff_cap,
                }
            else:
                raw_weekly = weekly_target if weekly_target > 0 else target * 7
                eff_weekly = max(1, round(raw_weekly * active_days / 7.0)) if active_days < 7 else raw_weekly
                score = min(100, round(total_7d * 100 / eff_weekly))
                status = "good" if score >= 85 else ("warn" if score >= 55 else "bad")
                if unit.lower() == "min":
                    lbl = f"7d: {format_compact_dur(total_7d)}/{format_compact_dur(eff_weekly)}"
                else:
                    lbl = f"7d: {format_compact_num(total_7d)}/{format_compact_num(eff_weekly)}"
                return {
                    "importance": importance,
                    "mode": mode,
                    "status": status,
                    "score": score,
                    "label": lbl,
                    "detail": f"{total_7d}/{eff_weekly}{unit_sfx} over {active_days}d",
                    "actual_7d": total_7d,
                    "target_7d": eff_weekly,
                }

        # daily_strict mode
        met = 0
        denom = 0
        cur = win_start
        while cur <= target_date:
            tot = day_totals.get(cur, 0)
            if direction == "max":
                if tot > 0:
                    denom += 1
                    if tot <= target:
                        met += 1
            else:
                if cur == today_date and tot < target:
                    pass  # Today not over yet
                else:
                    denom += 1
                    if tot >= target:
                        met += 1
            cur += timedelta(days=1)
        if denom == 0:
            return {
                "importance": importance,
                "mode": mode,
                "status": "good",
                "score": 100,
                "label": "In progress",
                "detail": "Evaluating as days complete",
                "actual_7d": met,
                "target_7d": 1,
            }
        score = min(100, round(met * 100 / denom))
        status = "good" if score >= 85 else ("warn" if score >= 55 else "bad")
        return {
            "importance": importance,
            "mode": mode,
            "status": status,
            "score": score,
            "label": f"7d: {met}/{denom}d",
            "detail": f"Hit daily target on {met}/{denom} day{'s' if denom != 1 else ''}",
            "actual_7d": met,
            "target_7d": denom,
        }

    def get_scorecard(self, date_override: str | None = None) -> dict[str, Any]:
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        target_date = date.fromisoformat(target_str)
        today_date = info.logical_date

        items: list[dict[str, Any]] = []
        with self._lock:
            c_rows = self._conn.execute(
                "SELECT * FROM counters WHERE archived = 0 ORDER BY pinned DESC, sort_order ASC, created_at ASC"
            ).fetchall()
            t_rows = self._conn.execute(
                "SELECT * FROM tasks WHERE archived = 0 AND repeat_rule != 'none' ORDER BY priority DESC, sort_order ASC, created_at ASC"
            ).fetchall()
            for r in c_rows:
                ev = self._evaluate_counter(r, target_date, today_date)
                items.append({"kind": "counter", "id": r["id"], "name": r["name"], "unit": r["unit"], **ev})
            for r in t_rows:
                ev = self._evaluate_task(r, target_date, today_date)
                items.append({"kind": "task", "id": r["id"], "name": r["title"], "unit": "", **ev})

        imp_rank = {"core": 0, "standard": 1, "optional": 2}
        st_rank = {"bad": 0, "warn": 1, "good": 2, "flexible": 3}
        items.sort(key=lambda x: (imp_rank.get(x["importance"], 1), st_rank.get(x["status"], 3), x["name"].lower()))

        w_sum = 0
        w_total = 0
        core_scores: list[int] = []
        std_scores: list[int] = []
        counts = {"good": 0, "warn": 0, "bad": 0, "flexible": 0}
        for it in items:
            counts[it["status"]] = counts.get(it["status"], 0) + 1
            sc = it["score"]
            if sc is not None:
                w = IMPORTANCE_WEIGHT.get(it["importance"], 1)
                w_sum += sc * w
                w_total += w
                if it["importance"] == "core":
                    core_scores.append(sc)
                elif it["importance"] == "standard":
                    std_scores.append(sc)

        return {
            "logical_date": target_str,
            "overall_score": round(w_sum / w_total) if w_total > 0 else None,
            "core_score": round(sum(core_scores) / len(core_scores)) if core_scores else None,
            "standard_score": round(sum(std_scores) / len(std_scores)) if std_scores else None,
            "counts": counts,
            "items": items,
        }

    def _serialize_task(
        self,
        row: sqlite3.Row,
        target_date: date,
        completion_map: dict[str, tuple[str, int]],
    ) -> dict[str, Any]:
        repeat_rule = row["repeat_rule"]
        repeat_days = self._parse_repeat_days(row["repeat_days"])
        is_recurring = repeat_rule != "none"
        if is_recurring:
            comp = completion_map.get(row["id"])
            completed_at = comp[0] if comp else None
            duration_min = comp[1] if comp else 0
            completed = comp is not None
            skipped = (not completed) and (
                self._conn.execute(
                    "SELECT 1 FROM task_skips WHERE task_id = ? AND logical_date = ?",
                    (row["id"], target_date.isoformat()),
                ).fetchone()
                is not None
            )
            stats = self._task_stats(row, target_date)
        else:
            completed = row["completed_date"] is not None
            completed_at = row["completed_at"]
            skipped = (not completed) and (row["skipped_date"] is not None)
            duration_min = int(row["duration_min"] or 0) if completed else 0
            oneoff_durations = (
                {
                    "avg": duration_min,
                    "total": duration_min,
                    "samples": 1,
                    "log": [{"date": row["completed_date"], "duration_min": duration_min}],
                }
                if completed and duration_min > 0
                else {"avg": None, "total": 0, "samples": 0, "log": []}
            )
            stats = {
                "streak": 0, "best_streak": 0, "total_done": 1 if completed else 0, "recent": "",
                "available": True, "available_on": None,
                "ticked_times": self._ticked_times(None, 0, []),
                "durations": oneoff_durations,
            }
        check_key = target_date.isoformat() if is_recurring else ONE_OFF_CHECK_KEY
        return {
            "id": row["id"],
            "title": row["title"],
            "section": "general",
            "is_recurring": is_recurring,
            "repeat_rule": repeat_rule,
            "repeat_days": repeat_days,
            "list_name": row["list_name"],
            "priority": row["priority"],
            "time_of_day": row["time_of_day"],
            "min_gap_days": row["min_gap_days"],
            "max_per_week": row["max_per_week"],
            "notes": row["notes"],
            "due_date": row["due_date"],
            "sort_order": row["sort_order"],
            "archived": bool(row["archived"]),
            "completed": completed,
            "skipped": skipped,
            "completed_date": target_date.isoformat() if (is_recurring and completed) else row["completed_date"],
            "completed_at": completed_at,
            "duration_min": duration_min,
            "default_duration_min": int(row["default_duration_min"] or 0),
            "time_category": row["time_category"],
            "importance": row["importance"],
            "eval_mode": row["eval_mode"],
            "weekly_target_min": int(row["weekly_target_min"] or 0),
            "evaluation": self._evaluate_task(row, target_date, self.current_day_info().logical_date),
            **stats,
            "subtasks": self._subtasks_for(row["id"], check_key),
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
        }

    def _serialize_counter(
        self,
        row: sqlite3.Row,
        target_str: str,
        entries: list[dict[str, Any]],
    ) -> dict[str, Any]:
        try:
            quick_adds = json.loads(row["quick_adds"])
            if not isinstance(quick_adds, list):
                quick_adds = [1, 5, 10]
            quick_adds = [int(x) for x in quick_adds if isinstance(x, int) and x != 0][:8]
        except (ValueError, TypeError):
            quick_adds = [1, 5, 10]
        total = sum(e["amount"] for e in entries)
        target = int(row["target"])
        remaining = (target - total) if target > 0 else 0
        return {
            "id": row["id"],
            "name": row["name"],
            "unit": row["unit"],
            "target": target,
            "direction": row["direction"],
            "quick_adds": quick_adds or [1, 5, 10],
            "pinned": bool(row["pinned"]),
            "sort_order": row["sort_order"],
            "archived": bool(row["archived"]),
            "time_category": row["time_category"],
            "importance": row["importance"],
            "eval_mode": row["eval_mode"],
            "weekly_target": int(row["weekly_target"] or 0),
            "evaluation": self._evaluate_counter(row, date.fromisoformat(target_str), self.current_day_info().logical_date),
            "logical_date": target_str,
            "total": total,
            "remaining": remaining,
            "entries": entries,
            "created_at": row["created_at"],
            "updated_at": row["updated_at"],
        }

    def get_counters(self, date_override: str | None = None, include_archived: bool = False) -> list[dict[str, Any]]:
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        with self._lock:
            where = "" if include_archived else "WHERE archived = 0"
            c_rows = self._conn.execute(
                f"SELECT * FROM counters {where} ORDER BY pinned DESC, sort_order ASC, created_at ASC"
            ).fetchall()
            e_rows = self._conn.execute(
                "SELECT id, counter_id, logical_date, amount, label, logged_at "
                "FROM counter_entries WHERE logical_date = ? ORDER BY logged_at ASC, rowid ASC",
                (target_str,),
            ).fetchall()
        by_counter: dict[str, list[dict[str, Any]]] = {}
        for r in e_rows:
            by_counter.setdefault(r["counter_id"], []).append(dict(r))
        return [self._serialize_counter(c, target_str, by_counter.get(c["id"], [])) for c in c_rows]

    def get_counter(self, counter_id: str, date_override: str | None = None) -> dict[str, Any] | None:
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        with self._lock:
            c = self._conn.execute("SELECT * FROM counters WHERE id = ?", (counter_id,)).fetchone()
            if c is None:
                return None
            e_rows = self._conn.execute(
                "SELECT id, counter_id, logical_date, amount, label, logged_at "
                "FROM counter_entries WHERE counter_id = ? AND logical_date = ? ORDER BY logged_at ASC, rowid ASC",
                (counter_id, target_str),
            ).fetchall()
        return self._serialize_counter(c, target_str, [dict(r) for r in e_rows])

    def create_counter(self, payload: dict[str, Any]) -> dict[str, Any]:
        name = str(payload.get("name", "")).strip()
        if not name:
            raise ValueError("name is required")
        unit = str(payload.get("unit", "")).strip()
        target = payload.get("target", 0)
        if not isinstance(target, int) or isinstance(target, bool) or not (0 <= target <= 1_000_000):
            raise ValueError("target must be an integer between 0 and 1000000")
        direction = str(payload.get("direction", "min")).strip()
        if direction not in VALID_DIRECTIONS:
            raise ValueError(f"direction must be one of {VALID_DIRECTIONS}")
        raw_quick = payload.get("quick_adds")
        if raw_quick is None:
            quick_adds = [1, 5, 10] if target <= 100 else [100, 200, 500]
        else:
            quick_adds = parse_int_list(raw_quick, "quick_adds", -100000, 100000, 8)
            quick_adds = [x for x in quick_adds if x != 0]
            if not quick_adds:
                raise ValueError("quick_adds must contain at least one non-zero integer")
        pinned = 1 if bool(payload.get("pinned", True)) else 0
        sort_order = int(payload.get("sort_order", 0))
        time_category = self._normalize_time_category(payload.get("time_category"), allow_empty=True)
        importance = str(payload.get("importance", "standard")).strip().lower() or "standard"
        if importance not in VALID_IMPORTANCE:
            raise ValueError(f"importance must be one of {VALID_IMPORTANCE}")
        default_mode = "weekly_budget" if target > 0 else "flexible"
        eval_mode = str(payload.get("eval_mode", default_mode)).strip().lower() or default_mode
        if eval_mode not in VALID_COUNTER_EVAL_MODES:
            raise ValueError(f"eval_mode must be one of {VALID_COUNTER_EVAL_MODES}")
        weekly_target = self._int_field(payload, "weekly_target", 0, 0, 10_000_000)
        counter_id = str(payload.get("id") or "").strip() or uuid.uuid4().hex[:12]
        now_iso = utc_now_iso(self._now())

        with self._lock:
            self._conn.execute(
                """
                INSERT INTO counters
                    (id, name, unit, target, direction, quick_adds, pinned, sort_order, archived,
                     time_category, importance, eval_mode, weekly_target, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?)
                """,
                (
                    counter_id, name, unit, target, direction, json.dumps(quick_adds),
                    pinned, sort_order, time_category, importance, eval_mode, weekly_target, now_iso, now_iso,
                ),
            )
            self._conn.commit()
        return self.get_counter(counter_id)  # type: ignore[return-value]

    def update_counter(self, counter_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute("SELECT * FROM counters WHERE id = ?", (counter_id,)).fetchone()
            if existing is None:
                return None
            name = existing["name"]
            if "name" in payload:
                name = str(payload["name"]).strip()
                if not name:
                    raise ValueError("name cannot be empty")
            unit = existing["unit"]
            if "unit" in payload:
                unit = str(payload["unit"]).strip()
            target = existing["target"]
            if "target" in payload:
                t = payload["target"]
                if not isinstance(t, int) or isinstance(t, bool) or not (0 <= t <= 1_000_000):
                    raise ValueError("target must be an integer between 0 and 1000000")
                target = t
            direction = existing["direction"]
            if "direction" in payload:
                d = str(payload["direction"]).strip()
                if d not in VALID_DIRECTIONS:
                    raise ValueError(f"direction must be one of {VALID_DIRECTIONS}")
                direction = d
            quick_adds_json = existing["quick_adds"]
            if "quick_adds" in payload:
                qa = parse_int_list(payload["quick_adds"], "quick_adds", -100000, 100000, 8)
                qa = [x for x in qa if x != 0]
                if not qa:
                    raise ValueError("quick_adds must contain at least one non-zero integer")
                quick_adds_json = json.dumps(qa)
            pinned = existing["pinned"]
            if "pinned" in payload:
                pinned = 1 if bool(payload["pinned"]) else 0
            sort_order = existing["sort_order"]
            if "sort_order" in payload:
                sort_order = int(payload["sort_order"])
            archived = existing["archived"]
            if "archived" in payload:
                archived = 1 if bool(payload["archived"]) else 0
            time_category = existing["time_category"]
            if "time_category" in payload:
                time_category = self._normalize_time_category(payload["time_category"], allow_empty=True)
            importance = existing["importance"]
            if "importance" in payload:
                importance = str(payload["importance"] or "standard").strip().lower()
                if importance not in VALID_IMPORTANCE:
                    raise ValueError(f"importance must be one of {VALID_IMPORTANCE}")
            eval_mode = existing["eval_mode"]
            if "eval_mode" in payload:
                eval_mode = str(payload["eval_mode"] or "weekly_budget").strip().lower()
                if eval_mode not in VALID_COUNTER_EVAL_MODES:
                    raise ValueError(f"eval_mode must be one of {VALID_COUNTER_EVAL_MODES}")
            weekly_target = self._int_field(payload, "weekly_target", int(existing["weekly_target"] or 0), 0, 10_000_000)
            now_iso = utc_now_iso(self._now())
            self._conn.execute(
                """
                UPDATE counters
                SET name = ?, unit = ?, target = ?, direction = ?, quick_adds = ?,
                    pinned = ?, sort_order = ?, archived = ?, time_category = ?,
                    importance = ?, eval_mode = ?, weekly_target = ?, updated_at = ?
                WHERE id = ?
                """,
                (
                    name, unit, target, direction, quick_adds_json, pinned, sort_order, archived,
                    time_category, importance, eval_mode, weekly_target, now_iso, counter_id,
                ),
            )
            self._conn.commit()
        return self.get_counter(counter_id)

    def delete_counter(self, counter_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute("DELETE FROM counters WHERE id = ?", (counter_id,))
            self._conn.commit()
            return cur.rowcount > 0

    def add_counter_entry(self, counter_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        amount = payload.get("amount")
        if not isinstance(amount, int) or isinstance(amount, bool) or amount == 0 or abs(amount) > 1_000_000:
            raise ValueError("amount must be a non-zero integer within ±1000000")
        info = self.current_day_info()
        target_str = validate_date_str(payload.get("date"), "date") or info.logical_date_str
        entry_id = uuid.uuid4().hex[:12]
        logged_at = utc_now_iso(self._now())

        with self._lock:
            counter = self._conn.execute("SELECT unit FROM counters WHERE id = ?", (counter_id,)).fetchone()
            if counter is None:
                return None
            unit_suffix = f" {counter['unit']}" if counter["unit"] else ""
            default_label = f"+{amount}{unit_suffix}" if amount > 0 else f"{amount}{unit_suffix}"
            label = str(payload.get("label", "")).strip() or default_label
            self._conn.execute(
                "INSERT INTO counter_entries (id, counter_id, logical_date, amount, label, logged_at) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                (entry_id, counter_id, target_str, amount, label, logged_at),
            )
            self._conn.commit()

        entry = {
            "id": entry_id,
            "counter_id": counter_id,
            "logical_date": target_str,
            "amount": amount,
            "label": label,
            "logged_at": logged_at,
        }
        return {"entry": entry, "counter": self.get_counter(counter_id, target_str)}

    def update_counter_entry(self, entry_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute("SELECT * FROM counter_entries WHERE id = ?", (entry_id,)).fetchone()
            if existing is None:
                return None
            amount = existing["amount"]
            if "amount" in payload:
                val = payload["amount"]
                if not isinstance(val, int) or isinstance(val, bool) or val == 0 or abs(val) > 1_000_000:
                    raise ValueError("amount must be a non-zero integer within ±1000000")
                amount = val
            label = existing["label"]
            if "label" in payload:
                label = str(payload["label"]).strip() or f"{amount}"
            logical_date = existing["logical_date"]
            if "date" in payload:
                logical_date = validate_date_str(payload["date"], "date") or logical_date
            self._conn.execute(
                "UPDATE counter_entries SET amount = ?, label = ?, logical_date = ? WHERE id = ?",
                (amount, label, logical_date, entry_id),
            )
            self._conn.commit()
            updated = dict(self._conn.execute("SELECT * FROM counter_entries WHERE id = ?", (entry_id,)).fetchone())
        return {"entry": updated, "counter": self.get_counter(updated["counter_id"], logical_date)}

    def delete_counter_entry(self, entry_id: str) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute(
                "SELECT counter_id, logical_date FROM counter_entries WHERE id = ?", (entry_id,)
            ).fetchone()
            if existing is None:
                return None
            counter_id = existing["counter_id"]
            logical_date = existing["logical_date"]
            self._conn.execute("DELETE FROM counter_entries WHERE id = ?", (entry_id,))
            self._conn.commit()
        return {"deleted": entry_id, "counter": self.get_counter(counter_id, logical_date)}

    # Quick Logs / Daily Notes
    @staticmethod
    def _serialize_log(row: sqlite3.Row) -> dict[str, Any]:
        return {
            "id": row["id"],
            "logical_date": row["logical_date"],
            "text": row["text"],
            "tag": row["tag"],
            "category": row["category"],
            "duration_min": int(row["duration_min"]),
            "logged_at": row["logged_at"],
        }

    def get_logs(
        self,
        date_override: str | None = None,
        days: int | None = None,
        tag: str | None = None,
    ) -> list[dict[str, Any]]:
        info = self.current_day_info()
        tag_filter = (tag or "").strip().lower()
        with self._lock:
            if days is not None:
                n = max(1, min(90, int(days)))
                end_date = date.fromisoformat(validate_date_str(date_override, "date") or info.logical_date_str)
                start_str = (end_date - timedelta(days=n - 1)).isoformat()
                end_str = end_date.isoformat()
                if tag_filter:
                    rows = self._conn.execute(
                        "SELECT * FROM day_logs WHERE logical_date BETWEEN ? AND ? AND LOWER(tag) = ? "
                        "ORDER BY logical_date DESC, logged_at DESC, rowid DESC",
                        (start_str, end_str, tag_filter),
                    ).fetchall()
                else:
                    rows = self._conn.execute(
                        "SELECT * FROM day_logs WHERE logical_date BETWEEN ? AND ? "
                        "ORDER BY logical_date DESC, logged_at DESC, rowid DESC",
                        (start_str, end_str),
                    ).fetchall()
            else:
                target_str = validate_date_str(date_override, "date") or info.logical_date_str
                if tag_filter:
                    rows = self._conn.execute(
                        "SELECT * FROM day_logs WHERE logical_date = ? AND LOWER(tag) = ? "
                        "ORDER BY logged_at ASC, rowid ASC",
                        (target_str, tag_filter),
                    ).fetchall()
                else:
                    rows = self._conn.execute(
                        "SELECT * FROM day_logs WHERE logical_date = ? ORDER BY logged_at ASC, rowid ASC",
                        (target_str,),
                    ).fetchall()
        return [self._serialize_log(r) for r in rows]

    def create_log(self, payload: dict[str, Any]) -> dict[str, Any]:
        category = self._normalize_time_category(payload.get("category"), allow_empty=True)
        duration_min = self._int_field(payload, "duration_min", 0, 0, 1440)
        text = str(payload.get("text", "")).strip()
        if not text and category and duration_min > 0:
            text = category.capitalize()
        if not text:
            raise ValueError("text is required")
        if len(text) > MAX_LOG_TEXT_LEN:
            raise ValueError(f"text must be at most {MAX_LOG_TEXT_LEN} characters")
        tag = str(payload.get("tag", "")).strip()
        if len(tag) > MAX_LOG_TAG_LEN:
            raise ValueError(f"tag must be at most {MAX_LOG_TAG_LEN} characters")
        info = self.current_day_info()
        target_str = validate_date_str(payload.get("date"), "date") or info.logical_date_str
        log_id = uuid.uuid4().hex[:12]
        logged_at = utc_now_iso(self._now())
        with self._lock:
            self._conn.execute(
                "INSERT INTO day_logs (id, logical_date, text, tag, category, duration_min, logged_at) "
                "VALUES (?, ?, ?, ?, ?, ?, ?)",
                (log_id, target_str, text, tag, category, duration_min, logged_at),
            )
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM day_logs WHERE id = ?", (log_id,)).fetchone()
        return self._serialize_log(row)

    def update_log(self, log_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute("SELECT * FROM day_logs WHERE id = ?", (log_id,)).fetchone()
            if existing is None:
                return None
            category = existing["category"]
            if "category" in payload:
                category = self._normalize_time_category(payload["category"], allow_empty=True)
            text = existing["text"]
            if "text" in payload:
                text = str(payload["text"]).strip()
                if not text:
                    raise ValueError("text cannot be empty")
                if len(text) > MAX_LOG_TEXT_LEN:
                    raise ValueError(f"text must be at most {MAX_LOG_TEXT_LEN} characters")
            tag = existing["tag"]
            if "tag" in payload:
                tag = str(payload["tag"] or "").strip()
                if len(tag) > MAX_LOG_TAG_LEN:
                    raise ValueError(f"tag must be at most {MAX_LOG_TAG_LEN} characters")
            duration_min = self._int_field(payload, "duration_min", int(existing["duration_min"]), 0, 1440)
            logical_date = existing["logical_date"]
            if "date" in payload:
                logical_date = validate_date_str(payload["date"], "date") or logical_date
            self._conn.execute(
                "UPDATE day_logs SET text = ?, tag = ?, category = ?, duration_min = ?, logical_date = ? WHERE id = ?",
                (text, tag, category, duration_min, logical_date, log_id),
            )
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM day_logs WHERE id = ?", (log_id,)).fetchone()
        return self._serialize_log(row)

    def delete_log(self, log_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute("DELETE FROM day_logs WHERE id = ?", (log_id,))
            self._conn.commit()
            return cur.rowcount > 0

    # Editable Activity Categories
    @staticmethod
    def _serialize_category(row: sqlite3.Row) -> dict[str, Any]:
        return {
            "key": row["key"],
            "name": row["name"],
            "short_label": row["short_label"] or row["name"],
            "description": row["description"],
            "color_hex": row["color_hex"],
            "bucket": row["bucket"],
            "is_productive": row["bucket"] == "productive",
            "sort_order": int(row["sort_order"]),
        }

    def get_categories(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT * FROM time_categories ORDER BY sort_order ASC, created_at ASC"
            ).fetchall()
        return [self._serialize_category(r) for r in rows]

    def _category_lookup(self) -> tuple[list[dict[str, Any]], dict[str, dict[str, Any]]]:
        cats = self.get_categories()
        return cats, {c["key"]: c for c in cats}

    def _resolve_category_key(self, raw: Any, valid_keys: set[str] | None = None) -> str | None:
        val = str(raw or "").strip().lower()
        if not val:
            return None
        if valid_keys is None:
            valid_keys = {c["key"] for c in self.get_categories()}
        if val in valid_keys:
            return val
        alias = LEGACY_CATEGORY_ALIASES.get(val)
        if alias and alias in valid_keys:
            return alias
        return None

    def _normalize_time_category(self, raw: Any, allow_empty: bool = False) -> str:
        val = str(raw or "").strip().lower()
        cats = self.get_categories()
        valid_keys = {c["key"] for c in cats}
        if not val:
            if allow_empty:
                return ""
            raise ValueError(f"category must be one of {sorted(valid_keys)}")
        mapped = self._resolve_category_key(val, valid_keys)
        if mapped is None:
            raise ValueError(f"category must be one of {sorted(valid_keys)}")
        return mapped

    @staticmethod
    def _slugify_category_key(name: str) -> str:
        slug = re.sub(r"[^a-z0-9]+", "_", name.strip().lower()).strip("_")[:28]
        return slug or f"cat_{uuid.uuid4().hex[:6]}"

    def create_category(self, payload: dict[str, Any]) -> dict[str, Any]:
        name = str(payload.get("name", "")).strip()
        if not name:
            raise ValueError("name is required")
        if len(name) > 40:
            raise ValueError("name must be at most 40 characters")
        short_label = str(payload.get("short_label", "") or "").strip()[:16] or name[:12]
        description = str(payload.get("description", "") or "").strip()[:160]
        color_hex = str(payload.get("color_hex", "#818CF8") or "#818CF8").strip().upper()
        if not COLOR_HEX_RE.match(color_hex):
            raise ValueError("color_hex must be #RRGGBB")
        bucket = str(payload.get("bucket", "productive") or "productive").strip().lower()
        if bucket not in VALID_CATEGORY_BUCKETS:
            raise ValueError(f"bucket must be one of {VALID_CATEGORY_BUCKETS}")
        raw_key = str(payload.get("key", "") or "").strip().lower()
        with self._lock:
            existing_keys = {
                r["key"] for r in self._conn.execute("SELECT key FROM time_categories").fetchall()
            }
            if raw_key:
                if not CATEGORY_KEY_RE.match(raw_key):
                    raise ValueError("key must match [a-z0-9][a-z0-9_-]{0,31}")
                if raw_key in existing_keys:
                    raise ValueError(f"category '{raw_key}' already exists")
                key = raw_key
            else:
                base = self._slugify_category_key(name)
                key = base
                idx = 2
                while key in existing_keys:
                    key = f"{base[:26]}_{idx}"
                    idx += 1
            if "sort_order" in payload:
                sort_order = self._int_field(payload, "sort_order", 0, -10000, 10000)
            else:
                max_row = self._conn.execute(
                    "SELECT COALESCE(MAX(sort_order), -10) FROM time_categories"
                ).fetchone()
                sort_order = int(max_row[0]) + 10
            now_iso = utc_now_iso(self._now())
            self._conn.execute(
                """
                INSERT INTO time_categories
                    (key, name, short_label, description, color_hex, bucket, sort_order, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                (key, name, short_label, description, color_hex, bucket, sort_order, now_iso, now_iso),
            )
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM time_categories WHERE key = ?", (key,)).fetchone()
        return self._serialize_category(row)

    def update_category(self, key: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        cat_key = str(key or "").strip().lower()
        with self._lock:
            existing = self._conn.execute(
                "SELECT * FROM time_categories WHERE key = ?", (cat_key,)
            ).fetchone()
            if existing is None:
                return None
            name = existing["name"]
            if "name" in payload:
                name = str(payload["name"] or "").strip()
                if not name:
                    raise ValueError("name is required")
                if len(name) > 40:
                    raise ValueError("name must be at most 40 characters")
            short_label = existing["short_label"]
            if "short_label" in payload:
                short_label = str(payload["short_label"] or "").strip()[:16] or name[:12]
            description = existing["description"]
            if "description" in payload:
                description = str(payload["description"] or "").strip()[:160]
            color_hex = existing["color_hex"]
            if "color_hex" in payload:
                color_hex = str(payload["color_hex"] or "").strip().upper()
                if not COLOR_HEX_RE.match(color_hex):
                    raise ValueError("color_hex must be #RRGGBB")
            bucket = existing["bucket"]
            if "bucket" in payload:
                bucket = str(payload["bucket"] or "").strip().lower()
                if bucket not in VALID_CATEGORY_BUCKETS:
                    raise ValueError(f"bucket must be one of {VALID_CATEGORY_BUCKETS}")
            sort_order = self._int_field(payload, "sort_order", int(existing["sort_order"]), -10000, 10000)
            now_iso = utc_now_iso(self._now())
            self._conn.execute(
                """
                UPDATE time_categories
                SET name = ?, short_label = ?, description = ?, color_hex = ?, bucket = ?, sort_order = ?, updated_at = ?
                WHERE key = ?
                """,
                (name, short_label, description, color_hex, bucket, sort_order, now_iso, cat_key),
            )
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM time_categories WHERE key = ?", (cat_key,)).fetchone()
        return self._serialize_category(row)

    def delete_category(self, key: str) -> bool:
        cat_key = str(key or "").strip().lower()
        with self._lock:
            existing = self._conn.execute(
                "SELECT key FROM time_categories WHERE key = ?", (cat_key,)
            ).fetchone()
            if existing is None:
                return False
            count = self._conn.execute("SELECT COUNT(*) FROM time_categories").fetchone()[0]
            if count <= 1:
                raise ValueError("cannot delete the last remaining category")
            self._conn.execute("DELETE FROM time_categories WHERE key = ?", (cat_key,))
            self._conn.execute("UPDATE tasks SET time_category = '' WHERE time_category = ?", (cat_key,))
            self._conn.execute("UPDATE counters SET time_category = '' WHERE time_category = ?", (cat_key,))
            self._conn.execute("UPDATE day_logs SET category = '' WHERE category = ?", (cat_key,))
            running = self.get_active_timer()
            if running and running["category"] == cat_key:
                self._set_active_timer(None)
            self._conn.commit()
            return True

    # Activity Time Tracking & Live Timer

    @staticmethod
    def _serialize_time_entry(row: sqlite3.Row) -> dict[str, Any]:
        return {
            "id": row["id"],
            "logical_date": row["logical_date"],
            "category": row["category"],
            "duration_min": int(row["duration_min"]),
            "note": row["note"],
            "logged_at": row["logged_at"],
        }

    def get_active_timer(self) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute(
                "SELECT value FROM settings WHERE key = 'active_timer'"
            ).fetchone()
        if not row or not row["value"]:
            return None
        try:
            data = json.loads(row["value"])
            cat = self._resolve_category_key(data.get("category", ""))
            started_at = str(data.get("started_at", ""))
            if not cat or not started_at:
                return None
            return {"category": cat, "started_at": started_at, "note": str(data.get("note", ""))}
        except (ValueError, TypeError):
            return None

    def _set_active_timer(self, timer: dict[str, Any] | None) -> None:
        if timer is None:
            self._conn.execute("DELETE FROM settings WHERE key = 'active_timer'")
        else:
            self._conn.execute(
                "INSERT INTO settings (key, value) VALUES ('active_timer', ?) "
                "ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                (json.dumps(timer, ensure_ascii=False),),
            )

    def _finish_running_timer_locked(self, discard: bool = False, note_override: str | None = None) -> dict[str, Any] | None:
        running = self.get_active_timer()
        if running is None:
            return None
        self._set_active_timer(None)
        if discard:
            return None
        now = self._now()
        try:
            started_dt = datetime.fromisoformat(running["started_at"].replace("Z", "+00:00"))
        except ValueError:
            return None
        elapsed_sec = (now - started_dt).total_seconds()
        if elapsed_sec < 30:
            return None
        duration_min = max(1, min(1440, int(round(elapsed_sec / 60.0))))
        note = str(note_override if note_override is not None else running.get("note", "")).strip()[:MAX_TIME_NOTE_LEN]
        text = note or running["category"].capitalize()
        info = self.current_day_info()
        log_id = uuid.uuid4().hex[:12]
        logged_at = utc_now_iso(now)
        self._conn.execute(
            "INSERT INTO day_logs (id, logical_date, text, tag, category, duration_min, logged_at) "
            "VALUES (?, ?, ?, '', ?, ?, ?)",
            (log_id, info.logical_date_str, text, running["category"], duration_min, logged_at),
        )
        row = self._conn.execute("SELECT * FROM day_logs WHERE id = ?", (log_id,)).fetchone()
        return self._serialize_log(row)

    def start_timer(self, payload: dict[str, Any]) -> dict[str, Any]:
        category = self._normalize_time_category(payload.get("category"), allow_empty=False)
        note = str(payload.get("note", "")).strip()
        if len(note) > MAX_TIME_NOTE_LEN:
            raise ValueError(f"note must be at most {MAX_TIME_NOTE_LEN} characters")
        started_at = utc_now_iso(self._now())
        timer = {"category": category, "started_at": started_at, "note": note}
        with self._lock:
            stopped_entry = self._finish_running_timer_locked(discard=False)
            self._set_active_timer(timer)
            self._conn.commit()
        return {"active_timer": timer, "stopped_entry": stopped_entry}

    def stop_timer(self, payload: dict[str, Any] | None = None) -> dict[str, Any]:
        data = payload or {}
        discard = bool(data.get("discard", False))
        note_override = str(data["note"]).strip() if "note" in data and data["note"] is not None else None
        with self._lock:
            entry = self._finish_running_timer_locked(discard=discard, note_override=note_override)
            self._conn.commit()
        return {"active_timer": None, "entry": entry}

    def get_time_entries(
        self,
        date_override: str | None = None,
        days: int | None = None,
    ) -> list[dict[str, Any]]:
        info = self.current_day_info()
        with self._lock:
            if days is not None:
                n = max(1, min(90, int(days)))
                end_date = date.fromisoformat(validate_date_str(date_override, "date") or info.logical_date_str)
                start_str = (end_date - timedelta(days=n - 1)).isoformat()
                end_str = end_date.isoformat()
                rows = self._conn.execute(
                    "SELECT * FROM time_entries WHERE logical_date BETWEEN ? AND ? "
                    "ORDER BY logical_date DESC, logged_at DESC, rowid DESC",
                    (start_str, end_str),
                ).fetchall()
            else:
                target_str = validate_date_str(date_override, "date") or info.logical_date_str
                rows = self._conn.execute(
                    "SELECT * FROM time_entries WHERE logical_date = ? ORDER BY logged_at ASC, rowid ASC",
                    (target_str,),
                ).fetchall()
        return [self._serialize_time_entry(r) for r in rows]

    def create_time_entry(self, payload: dict[str, Any]) -> dict[str, Any]:
        category = self._normalize_time_category(payload.get("category"), allow_empty=False)
        duration_min = self._int_field(payload, "duration_min", 0, 1, 1440)
        note = str(payload.get("note", "")).strip()
        if len(note) > MAX_TIME_NOTE_LEN:
            raise ValueError(f"note must be at most {MAX_TIME_NOTE_LEN} characters")
        info = self.current_day_info()
        target_str = validate_date_str(payload.get("date"), "date") or info.logical_date_str
        entry_id = uuid.uuid4().hex[:12]
        logged_at = utc_now_iso(self._now())
        with self._lock:
            self._conn.execute(
                "INSERT INTO time_entries (id, logical_date, category, duration_min, note, logged_at) "
                "VALUES (?, ?, ?, ?, ?, ?)",
                (entry_id, target_str, category, duration_min, note, logged_at),
            )
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM time_entries WHERE id = ?", (entry_id,)).fetchone()
        return self._serialize_time_entry(row)

    def update_time_entry(self, entry_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute("SELECT * FROM time_entries WHERE id = ?", (entry_id,)).fetchone()
            if existing is None:
                return None
            category = existing["category"]
            if "category" in payload:
                category = self._normalize_time_category(payload["category"], allow_empty=False)
            duration_min = self._int_field(payload, "duration_min", int(existing["duration_min"]), 1, 1440)
            note = existing["note"]
            if "note" in payload:
                note = str(payload["note"] or "").strip()
                if len(note) > MAX_TIME_NOTE_LEN:
                    raise ValueError(f"note must be at most {MAX_TIME_NOTE_LEN} characters")
            logical_date = existing["logical_date"]
            if "date" in payload:
                logical_date = validate_date_str(payload["date"], "date") or logical_date
            self._conn.execute(
                "UPDATE time_entries SET category = ?, duration_min = ?, note = ?, logical_date = ? WHERE id = ?",
                (category, duration_min, note, logical_date, entry_id),
            )
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM time_entries WHERE id = ?", (entry_id,)).fetchone()
        return self._serialize_time_entry(row)

    def delete_time_entry(self, entry_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute("DELETE FROM time_entries WHERE id = ?", (entry_id,))
            self._conn.commit()
            return cur.rowcount > 0

    def _compute_time_breakdown_range(
        self,
        start_str: str,
        end_str: str,
        include_items: bool = False,
    ) -> dict[str, dict[str, Any]]:
        """Aggregates minutes per logical_date across manual/timer time_entries, linked counters,
        linked timed tasks, and category-tagged quick logs without double-counting."""
        with self._lock:
            entry_rows = self._conn.execute(
                "SELECT id, logical_date, category, duration_min, note, logged_at "
                "FROM time_entries WHERE logical_date BETWEEN ? AND ? ORDER BY logged_at ASC, rowid ASC",
                (start_str, end_str),
            ).fetchall()
            counter_rows = self._conn.execute(
                """
                SELECT ce.id, ce.logical_date, c.time_category AS category, ce.amount, c.name, ce.label, ce.logged_at
                FROM counter_entries ce
                JOIN counters c ON c.id = ce.counter_id
                WHERE ce.logical_date BETWEEN ? AND ? AND c.time_category != '' AND ce.amount > 0
                ORDER BY ce.logged_at ASC, ce.rowid ASC
                """,
                (start_str, end_str),
            ).fetchall()
            rec_task_rows = self._conn.execute(
                """
                SELECT tc.logical_date, tc.task_id, t.title, t.time_category AS category, tc.duration_min, tc.completed_at
                FROM task_completions tc
                JOIN tasks t ON t.id = tc.task_id
                WHERE tc.logical_date BETWEEN ? AND ? AND tc.duration_min > 0 AND t.time_category != ''
                ORDER BY tc.completed_at ASC
                """,
                (start_str, end_str),
            ).fetchall()
            oneoff_task_rows = self._conn.execute(
                """
                SELECT completed_date AS logical_date, id AS task_id, title, time_category AS category, duration_min, completed_at
                FROM tasks
                WHERE repeat_rule = 'none' AND completed_date BETWEEN ? AND ? AND duration_min > 0 AND time_category != ''
                ORDER BY completed_at ASC
                """,
                (start_str, end_str),
            ).fetchall()
            log_rows = self._conn.execute(
                "SELECT id, logical_date, text, tag, category, duration_min, logged_at "
                "FROM day_logs WHERE logical_date BETWEEN ? AND ? AND duration_min > 0 AND (category != '' OR tag != '') "
                "ORDER BY logged_at ASC, rowid ASC",
                (start_str, end_str),
            ).fetchall()

        cats, cat_map = self._category_lookup()
        cat_keys = [c["key"] for c in cats]
        valid_keys = set(cat_keys)
        productive_keys = [c["key"] for c in cats if c["bucket"] == "productive"]
        personal_keys = [c["key"] for c in cats if c["bucket"] == "personal"]
        leisure_keys = [c["key"] for c in cats if c["bucket"] == "leisure"]

        per_day_cats: dict[str, dict[str, int]] = {}
        per_day_items: dict[str, list[dict[str, Any]]] = {}

        def add_chunk(d: str, raw_cat: str, mins: int, item: dict[str, Any] | None = None) -> None:
            cat = self._resolve_category_key(raw_cat, valid_keys)
            if not cat or mins <= 0:
                return
            cats_dict = per_day_cats.setdefault(d, {c: 0 for c in cat_keys})
            cats_dict[cat] = cats_dict.get(cat, 0) + mins
            if include_items and item is not None:
                per_day_items.setdefault(d, []).append(item)

        for r in entry_rows:
            mins = int(r["duration_min"])
            cat = self._resolve_category_key(r["category"], valid_keys)
            if not cat:
                continue
            add_chunk(
                r["logical_date"],
                cat,
                mins,
                {
                    "id": r["id"],
                    "source": "entry",
                    "category": cat,
                    "duration_min": mins,
                    "label": r["note"] or cat_map[cat]["name"],
                    "logged_at": r["logged_at"],
                },
            )

        for r in counter_rows:
            mins = int(r["amount"])
            cat = self._resolve_category_key(r["category"], valid_keys)
            if not cat:
                continue
            add_chunk(
                r["logical_date"],
                cat,
                mins,
                {
                    "id": r["id"],
                    "source": "counter",
                    "category": cat,
                    "duration_min": mins,
                    "label": f"{r['name']} ({r['label']})" if r["label"] else r["name"],
                    "logged_at": r["logged_at"],
                },
            )

        for r in [*rec_task_rows, *oneoff_task_rows]:
            mins = int(r["duration_min"])
            cat = self._resolve_category_key(r["category"], valid_keys)
            if not cat:
                continue
            add_chunk(
                r["logical_date"],
                cat,
                mins,
                {
                    "id": r["task_id"],
                    "source": "task",
                    "category": cat,
                    "duration_min": mins,
                    "label": r["title"],
                    "logged_at": r["completed_at"] or "",
                },
            )

        for r in log_rows:
            cat = self._resolve_category_key(r["category"], valid_keys) or self._resolve_category_key(
                r["tag"], valid_keys
            )
            if not cat:
                continue
            mins = int(r["duration_min"])
            add_chunk(
                r["logical_date"],
                cat,
                mins,
                {
                    "id": r["id"],
                    "source": "log",
                    "category": cat,
                    "duration_min": mins,
                    "label": r["text"],
                    "logged_at": r["logged_at"],
                },
            )

        out: dict[str, dict[str, Any]] = {}
        cur = date.fromisoformat(start_str)
        end_d = date.fromisoformat(end_str)
        while cur <= end_d:
            ds = cur.isoformat()
            by_cat = per_day_cats.get(ds, {c: 0 for c in cat_keys})
            productive = sum(by_cat.get(c, 0) for c in productive_keys)
            personal = sum(by_cat.get(c, 0) for c in personal_keys)
            leisure = sum(by_cat.get(c, 0) for c in leisure_keys)
            logged = productive + personal + leisure
            entry: dict[str, Any] = {
                "logical_date": ds,
                "by_category": by_cat,
                "productive_min": productive,
                "personal_min": personal,
                "leisure_min": leisure,
                "logged_min": logged,
            }
            if include_items:
                entry["items"] = per_day_items.get(ds, [])
            out[ds] = entry
            cur += timedelta(days=1)
        return out

    def get_time_stats(self, days: int = 14) -> dict[str, Any]:
        days = max(1, min(90, int(days)))
        info = self.current_day_info()
        start_day = info.logical_date - timedelta(days=days - 1)
        start_str = start_day.isoformat()
        end_str = info.logical_date_str
        cats = self.get_categories()
        cat_keys = [c["key"] for c in cats]
        by_day = self._compute_time_breakdown_range(start_str, end_str, include_items=False)
        day_list = [by_day[(start_day + timedelta(days=i)).isoformat()] for i in range(days)]
        total_by_cat = {
            c: sum(d["by_category"].get(c, 0) for d in day_list) for c in cat_keys
        }
        total_productive = sum(d["productive_min"] for d in day_list)
        total_personal = sum(d["personal_min"] for d in day_list)
        total_leisure = sum(d["leisure_min"] for d in day_list)
        return {
            "current_logical_date": end_str,
            "days_count": days,
            "active_timer": self.get_active_timer(),
            "categories": cats,
            "totals": {
                "by_category": total_by_cat,
                "productive_min": total_productive,
                "personal_min": total_personal,
                "leisure_min": total_leisure,
                "logged_min": total_productive + total_personal + total_leisure,
            },
            "days": day_list,
        }

    def _compute_weekly_category_targets(self) -> dict[str, int]:
        """Derives weekly minute targets per category directly from active non-flexible tasks & minute counters."""
        cats = self.get_categories()
        valid_keys = {c["key"] for c in cats}
        targets = {c["key"]: 0 for c in cats}
        with self._lock:
            c_rows = self._conn.execute(
                "SELECT time_category, unit, direction, target, weekly_target, eval_mode "
                "FROM counters WHERE archived = 0 AND time_category != ''"
            ).fetchall()
            t_rows = self._conn.execute(
                "SELECT time_category, repeat_rule, repeat_days, min_gap_days, max_per_week, "
                "default_duration_min, eval_mode, weekly_target_min "
                "FROM tasks WHERE archived = 0 AND repeat_rule != 'none' AND time_category != ''"
            ).fetchall()

        for r in c_rows:
            cat = self._resolve_category_key(r["time_category"], valid_keys)
            if not cat or r["eval_mode"] == "flexible":
                continue
            if r["direction"] != "min" or str(r["unit"] or "").strip().lower() != "min":
                continue
            wt = int(r["weekly_target"] or 0)
            daily = int(r["target"] or 0)
            targets[cat] += wt if wt > 0 else daily * 7

        for r in t_rows:
            cat = self._resolve_category_key(r["time_category"], valid_keys)
            if not cat or r["eval_mode"] == "flexible":
                continue
            per_wk = self._scheduled_days_per_week(r)
            dur = int(r["default_duration_min"] or 0)
            if r["eval_mode"] == "weekly_volume":
                wt = int(r["weekly_target_min"] or 0)
                if wt > 0:
                    targets[cat] += wt
                elif dur > 0:
                    targets[cat] += per_wk * dur
                else:
                    targets[cat] += 60
            else:
                if dur <= 0:
                    continue
                targets[cat] += per_wk * dur

        return targets

    def get_today(self, date_override: str | None = None) -> dict[str, Any]:
        settings = self.get_settings()
        info = compute_logical_day(self._now(), settings["timezone"], settings["day_start_hour"])
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        target_date = date.fromisoformat(target_str)
        current_date = info.logical_date

        with self._lock:
            all_tasks = self._conn.execute(
                """
                SELECT * FROM tasks
                WHERE archived = 0
                ORDER BY
                    priority DESC,
                    is_recurring DESC,
                    sort_order ASC,
                    created_at ASC
                """
            ).fetchall()
            comp_rows = self._conn.execute(
                "SELECT task_id, completed_at, duration_min FROM task_completions WHERE logical_date = ?",
                (target_str,),
            ).fetchall()
            comp_map = {r["task_id"]: (r["completed_at"], int(r["duration_min"] or 0)) for r in comp_rows}
            skip_set = {
                r["task_id"]
                for r in self._conn.execute(
                    "SELECT task_id FROM task_skips WHERE logical_date = ?",
                    (target_str,),
                ).fetchall()
            }

            tasks_out: list[dict[str, Any]] = []
            upcoming_count = 0
            for row in all_tasks:
                rule = row["repeat_rule"]
                if rule != "none":
                    rdays = self._parse_repeat_days(row["repeat_days"])
                    if self._task_scheduled_on(rule, rdays, target_date) or row["id"] in comp_map or row["id"] in skip_set:
                        tasks_out.append(self._serialize_task(row, target_date, comp_map))
                else:
                    comp_date = row["completed_date"]
                    skip_date = row["skipped_date"]
                    due = row["due_date"]
                    if comp_date is None and skip_date is None and due is not None and due > current_date.isoformat():
                        upcoming_count += 1
                    if target_date == current_date:
                        include = (
                            (comp_date is None and skip_date is None and (due is None or due <= target_str))
                            or (comp_date == target_str)
                            or (skip_date == target_str)
                        )
                    elif target_date < current_date:
                        include = (
                            (comp_date == target_str)
                            or (skip_date == target_str)
                            or (comp_date is None and skip_date is None and due == target_str)
                        )
                    else:
                        include = due == target_str
                    if include:
                        tasks_out.append(self._serialize_task(row, target_date, comp_map))

        counters = self.get_counters(target_str)
        logs = self.get_logs(target_str)
        time_entries = self.get_time_entries(target_str)
        week_start_str = (target_date - timedelta(days=6)).isoformat()
        week_range = self._compute_time_breakdown_range(week_start_str, target_str, include_items=True)
        time_summary = week_range[target_str]
        categories = self.get_categories()
        cat_keys = [c["key"] for c in categories]
        productive_keys = [c["key"] for c in categories if c["bucket"] == "productive"]
        week_by_cat = {c: sum(d["by_category"].get(c, 0) for d in week_range.values()) for c in cat_keys}
        week_targets = self._compute_weekly_category_targets()
        week_prod_target = sum(week_targets.get(c, 0) for c in productive_keys)
        week_prod = sum(d["productive_min"] for d in week_range.values())
        week_pers = sum(d["personal_min"] for d in week_range.values())
        week_leis = sum(d["leisure_min"] for d in week_range.values())
        time_week_summary = {
            "logical_date": target_str,
            "by_category": week_by_cat,
            "target_by_category": week_targets,
            "productive_min": week_prod,
            "personal_min": week_pers,
            "leisure_min": week_leis,
            "logged_min": week_prod + week_pers + week_leis,
            "target_min": week_prod_target,
        }
        return {
            "logical_date": target_str,
            "current_logical_date": info.logical_date_str,
            "is_today": target_date == current_date,
            "is_late_night": info.is_late_night if target_date == current_date else False,
            "next_reset_at": info.next_reset_at.isoformat(),
            "server_time": utc_now_iso(self._now()),
            "settings": settings,
            "categories": categories,
            "counters": counters,
            "tasks": tasks_out,
            "logs": logs,
            "active_timer": self.get_active_timer(),
            "time_entries": time_entries,
            "time_summary": time_summary,
            "time_week_summary": time_week_summary,
            "upcoming_count": upcoming_count,
        }

    def list_tasks(self, include_archived: bool = False) -> list[dict[str, Any]]:
        info = self.current_day_info()
        with self._lock:
            where = "" if include_archived else "WHERE archived = 0"
            rows = self._conn.execute(
                f"SELECT * FROM tasks {where} ORDER BY priority DESC, is_recurring DESC, sort_order ASC, created_at ASC"
            ).fetchall()
            comp_rows = self._conn.execute(
                "SELECT task_id, completed_at, duration_min FROM task_completions WHERE logical_date = ?",
                (info.logical_date_str,),
            ).fetchall()
            comp_map = {r["task_id"]: (r["completed_at"], int(r["duration_min"] or 0)) for r in comp_rows}
            return [self._serialize_task(r, info.logical_date, comp_map) for r in rows]

    def _normalize_repeat(self, payload: dict[str, Any], existing_rule: str = "none", existing_days: list[int] | None = None) -> tuple[str, list[int], int]:
        rule = existing_rule
        days = list(existing_days or [])
        if "repeat_rule" in payload:
            rule = str(payload["repeat_rule"]).strip()
            if rule not in VALID_REPEAT_RULES:
                raise ValueError(f"repeat_rule must be one of {VALID_REPEAT_RULES}")
        elif "is_recurring" in payload:
            if bool(payload["is_recurring"]):
                rule = existing_rule if existing_rule != "none" else "daily"
            else:
                rule = "none"

        if "repeat_days" in payload:
            raw_days = payload["repeat_days"]
            if raw_days:
                days = sorted(set(parse_int_list(raw_days, "repeat_days", 1, 7, 7)))
            else:
                days = []

        if rule == "weekly" and not days:
            days = [1, 2, 3, 4, 5, 6, 7]
        if rule != "weekly":
            days = []
        is_rec = 1 if rule != "none" else 0
        return rule, days, is_rec

    @staticmethod
    def _int_field(payload: dict[str, Any], key: str, default: int, lo: int, hi: int) -> int:
        if key not in payload or payload[key] is None:
            return default
        raw = payload[key]
        if isinstance(raw, bool):
            raise ValueError(f"{key} must be an integer {lo}..{hi}")
        try:
            val = int(raw)
        except (TypeError, ValueError) as exc:
            raise ValueError(f"{key} must be an integer {lo}..{hi}") from exc
        if not (lo <= val <= hi):
            raise ValueError(f"{key} must be an integer {lo}..{hi}")
        return val

    def _normalize_day_fields(
        self,
        payload: dict[str, Any],
        is_recurring: int,
        existing: sqlite3.Row | None = None,
    ) -> tuple[str, int, int]:
        """time_of_day ("anytime" means ""), min_gap_days 0..30 and max_per_week 0..7 (0 = no limit).
        Limits only apply to recurring tasks; a one-off task gets 0 for both."""
        tod = existing["time_of_day"] if existing is not None else ""
        if "time_of_day" in payload:
            tod = str(payload["time_of_day"] or "").strip().lower()
            if tod == "anytime":
                tod = ""
            if tod not in VALID_TIMES_OF_DAY:
                raise ValueError("time_of_day must be one of anytime, morning, day, evening")
        gap = self._int_field(payload, "min_gap_days", existing["min_gap_days"] if existing is not None else 0, 0, 30)
        week = self._int_field(payload, "max_per_week", existing["max_per_week"] if existing is not None else 0, 0, 7)
        if not is_recurring:
            gap = week = 0
        return tod, gap, week

    def create_task(self, payload: dict[str, Any]) -> dict[str, Any]:
        title = str(payload.get("title", "")).strip()
        if not title:
            raise ValueError("title is required")
        subtasks = self._parse_subtasks(payload["subtasks"]) if "subtasks" in payload else []
        repeat_rule, repeat_days, is_recurring = self._normalize_repeat(payload)
        time_of_day, min_gap, max_week = self._normalize_day_fields(payload, is_recurring)
        list_name = str(payload.get("list_name", "")).strip()
        priority = int(payload.get("priority", 0))
        if not (0 <= priority <= 3):
            raise ValueError("priority must be 0..3")
        notes = str(payload.get("notes", "")).strip()
        due_date = validate_date_str(payload.get("due_date"), "due_date")
        if is_recurring:
            due_date = None
        sort_order = int(payload.get("sort_order", 0))
        default_duration_min = self._int_field(payload, "default_duration_min", 0, 0, 1440)
        time_category = self._normalize_time_category(payload.get("time_category"), allow_empty=True)
        importance = str(payload.get("importance", "standard")).strip().lower() or "standard"
        if importance not in VALID_IMPORTANCE:
            raise ValueError(f"importance must be one of {VALID_IMPORTANCE}")
        eval_mode = str(payload.get("eval_mode", "cadence")).strip().lower() or "cadence"
        if eval_mode not in VALID_TASK_EVAL_MODES:
            raise ValueError(f"eval_mode must be one of {VALID_TASK_EVAL_MODES}")
        weekly_target_min = self._int_field(payload, "weekly_target_min", 0, 0, 10080)
        now_iso = utc_now_iso(self._now())
        task_id = uuid.uuid4().hex[:12]

        with self._lock:
            self._conn.execute(
                """
                INSERT INTO tasks
                    (id, title, section, is_recurring, repeat_rule, repeat_days, list_name, priority,
                     time_of_day, min_gap_days, max_per_week,
                     notes, due_date, sort_order, archived, default_duration_min, time_category,
                     importance, eval_mode, weekly_target_min, created_at, updated_at)
                VALUES (?, ?, 'general', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?)
                """,
                (
                    task_id, title, is_recurring, repeat_rule, json.dumps(repeat_days),
                    list_name, priority, time_of_day, min_gap, max_week,
                    notes, due_date, sort_order, default_duration_min, time_category,
                    importance, eval_mode, weekly_target_min, now_iso, now_iso,
                ),
            )
            self._replace_subtasks(task_id, subtasks)
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            info = self.current_day_info()
            return self._serialize_task(row, info.logical_date, {})

    def update_task(self, task_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if existing is None:
                return None

            title = existing["title"]
            if "title" in payload:
                title = str(payload["title"]).strip()
                if not title:
                    raise ValueError("title cannot be empty")
            subtasks = self._parse_subtasks(payload["subtasks"]) if "subtasks" in payload else None
            repeat_rule, repeat_days, is_recurring = self._normalize_repeat(
                payload,
                existing_rule=existing["repeat_rule"],
                existing_days=self._parse_repeat_days(existing["repeat_days"]),
            )
            time_of_day, min_gap, max_week = self._normalize_day_fields(payload, is_recurring, existing)
            list_name = existing["list_name"]
            if "list_name" in payload:
                list_name = str(payload["list_name"]).strip()
            priority = existing["priority"]
            if "priority" in payload:
                priority = int(payload["priority"])
                if not (0 <= priority <= 3):
                    raise ValueError("priority must be 0..3")
            notes = existing["notes"]
            if "notes" in payload:
                notes = str(payload["notes"]).strip()
            due_date = existing["due_date"]
            if "due_date" in payload:
                due_date = validate_date_str(payload["due_date"], "due_date")
            if is_recurring:
                due_date = None
            sort_order = existing["sort_order"]
            if "sort_order" in payload:
                sort_order = int(payload["sort_order"])
            archived = existing["archived"]
            if "archived" in payload:
                archived = 1 if bool(payload["archived"]) else 0
            default_duration_min = self._int_field(
                payload, "default_duration_min", int(existing["default_duration_min"] or 0), 0, 1440
            )
            time_category = existing["time_category"]
            if "time_category" in payload:
                time_category = self._normalize_time_category(payload["time_category"], allow_empty=True)
            importance = existing["importance"]
            if "importance" in payload:
                importance = str(payload["importance"] or "standard").strip().lower()
                if importance not in VALID_IMPORTANCE:
                    raise ValueError(f"importance must be one of {VALID_IMPORTANCE}")
            eval_mode = existing["eval_mode"]
            if "eval_mode" in payload:
                eval_mode = str(payload["eval_mode"] or "cadence").strip().lower()
                if eval_mode not in VALID_TASK_EVAL_MODES:
                    raise ValueError(f"eval_mode must be one of {VALID_TASK_EVAL_MODES}")
            weekly_target_min = self._int_field(payload, "weekly_target_min", int(existing["weekly_target_min"] or 0), 0, 10080)

            now_iso = utc_now_iso(self._now())
            self._conn.execute(
                """
                UPDATE tasks
                SET title = ?, section = 'general', is_recurring = ?, repeat_rule = ?, repeat_days = ?,
                    list_name = ?, priority = ?, time_of_day = ?, min_gap_days = ?, max_per_week = ?,
                    notes = ?, due_date = ?, sort_order = ?, archived = ?, default_duration_min = ?, time_category = ?,
                    importance = ?, eval_mode = ?, weekly_target_min = ?, updated_at = ?
                WHERE id = ?
                """,
                (
                    title, is_recurring, repeat_rule, json.dumps(repeat_days),
                    list_name, priority, time_of_day, min_gap, max_week,
                    notes, due_date, sort_order, archived, default_duration_min, time_category,
                    importance, eval_mode, weekly_target_min, now_iso, task_id,
                ),
            )
            if subtasks is not None:
                self._replace_subtasks(task_id, subtasks)
            self._conn.commit()
            return self._task_on(task_id, None)

    def _task_on(self, task_id: str, date_override: str | None) -> dict[str, Any] | None:
        """Serializes one task as seen on date_override (default: the current logical day)."""
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        with self._lock:
            row = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if row is None:
                return None
            comp = self._conn.execute(
                "SELECT completed_at, duration_min FROM task_completions WHERE task_id = ? AND logical_date = ?",
                (task_id, target_str),
            ).fetchone()
            comp_map = {task_id: (comp["completed_at"], int(comp["duration_min"] or 0))} if comp else {}
            return self._serialize_task(row, date.fromisoformat(target_str), comp_map)

    @staticmethod
    def _parse_subtasks(raw: Any) -> list[dict[str, Any]]:
        """Accepts ["title", ...] or [{"id"?: str, "title": str}, ...]; keeps the given order."""
        if not isinstance(raw, list) or len(raw) > MAX_SUBTASKS:
            raise ValueError(f"subtasks must be a list of at most {MAX_SUBTASKS} items")
        out: list[dict[str, Any]] = []
        for item in raw:
            if isinstance(item, str):
                item = {"title": item}
            if not isinstance(item, dict):
                raise ValueError("each subtask must be a string or an object with a title")
            title = str(item.get("title", "")).strip()
            if not title:
                raise ValueError("subtask title cannot be empty")
            sid = item.get("id")
            out.append({"id": str(sid) if sid else None, "title": title})
        return out

    def _replace_subtasks(self, task_id: str, subtasks: list[dict[str, Any]]) -> None:
        """Makes the task's subtasks exactly this list. Known ids keep their check history."""
        existing = {
            r["id"]
            for r in self._conn.execute("SELECT id FROM task_subtasks WHERE task_id = ?", (task_id,)).fetchall()
        }
        keep: set[str] = set()
        now_iso = utc_now_iso(self._now())
        for order, item in enumerate(subtasks):
            sid = item["id"]
            if sid in existing and sid not in keep:
                self._conn.execute(
                    "UPDATE task_subtasks SET title = ?, sort_order = ? WHERE id = ?",
                    (item["title"], order * 10, sid),
                )
            else:
                sid = uuid.uuid4().hex[:12]
                self._conn.execute(
                    "INSERT INTO task_subtasks (id, task_id, title, sort_order, created_at) VALUES (?, ?, ?, ?, ?)",
                    (sid, task_id, item["title"], order * 10, now_iso),
                )
            keep.add(sid)
        for sid in existing - keep:
            self._conn.execute("DELETE FROM task_subtasks WHERE id = ?", (sid,))

    def add_subtask(self, task_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        title = str(payload.get("title", "")).strip()
        if not title:
            raise ValueError("title is required")
        with self._lock:
            if self._conn.execute("SELECT 1 FROM tasks WHERE id = ?", (task_id,)).fetchone() is None:
                return None
            count, max_order = self._conn.execute(
                "SELECT COUNT(*), COALESCE(MAX(sort_order), -10) FROM task_subtasks WHERE task_id = ?",
                (task_id,),
            ).fetchone()
            if count >= MAX_SUBTASKS:
                raise ValueError(f"a task can have at most {MAX_SUBTASKS} subtasks")
            self._conn.execute(
                "INSERT INTO task_subtasks (id, task_id, title, sort_order, created_at) VALUES (?, ?, ?, ?, ?)",
                (uuid.uuid4().hex[:12], task_id, title, int(max_order) + 10, utc_now_iso(self._now())),
            )
            self._conn.commit()
        return self._task_on(task_id, None)

    def update_subtask(self, subtask_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute("SELECT * FROM task_subtasks WHERE id = ?", (subtask_id,)).fetchone()
            if row is None:
                return None
            title = row["title"]
            if "title" in payload:
                title = str(payload["title"]).strip()
                if not title:
                    raise ValueError("title cannot be empty")
            sort_order = int(payload.get("sort_order", row["sort_order"]))
            self._conn.execute(
                "UPDATE task_subtasks SET title = ?, sort_order = ? WHERE id = ?",
                (title, sort_order, subtask_id),
            )
            self._conn.commit()
        return self._task_on(row["task_id"], None)

    def delete_subtask(self, subtask_id: str) -> dict[str, Any] | None:
        with self._lock:
            row = self._conn.execute("SELECT task_id FROM task_subtasks WHERE id = ?", (subtask_id,)).fetchone()
            if row is None:
                return None
            self._conn.execute("DELETE FROM task_subtasks WHERE id = ?", (subtask_id,))
            self._conn.commit()
        return self._task_on(row["task_id"], None)

    def toggle_subtask(
        self,
        subtask_id: str,
        date_override: str | None = None,
        desired_done: bool | None = None,
    ) -> dict[str, Any] | None:
        """Checks or unchecks a subtask for a day and returns its task as seen that day.

        Checking the last open subtask completes the task; unchecking one of a fully
        checked list reopens it. A task completed by hand with open subtasks stays as is.
        """
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        with self._lock:
            sub = self._conn.execute("SELECT * FROM task_subtasks WHERE id = ?", (subtask_id,)).fetchone()
            if sub is None:
                return None
            task = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (sub["task_id"],)).fetchone()
            key = target_str if task["repeat_rule"] != "none" else ONE_OFF_CHECK_KEY
            before = self._subtasks_for(task["id"], key)
            all_done_before = bool(before) and all(s["done"] for s in before)
            currently = any(s["id"] == subtask_id and s["done"] for s in before)
            new_done = (not currently) if desired_done is None else bool(desired_done)
            if new_done and not currently:
                self._conn.execute(
                    "INSERT INTO subtask_checks (subtask_id, logical_date, checked_at) VALUES (?, ?, ?)",
                    (subtask_id, key, utc_now_iso(self._now())),
                )
            elif not new_done and currently:
                self._conn.execute(
                    "DELETE FROM subtask_checks WHERE subtask_id = ? AND logical_date = ?",
                    (subtask_id, key),
                )
            self._conn.commit()
            after = self._subtasks_for(task["id"], key)
            all_done_after = all(s["done"] for s in after)
            if all_done_after and not all_done_before:
                self.toggle_task(task["id"], target_str, True)
            elif all_done_before and not all_done_after:
                self.toggle_task(task["id"], target_str, False, clear_subtasks=False)
        return self._task_on(task["id"], target_str)

    def add_task_history(self, task_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        """Bulk-marks a recurring task done on past days, e.g. when importing from another app."""
        raw = payload.get("done")
        if not isinstance(raw, list) or len(raw) > 5000:
            raise ValueError("done must be a list of YYYY-MM-DD dates")
        days = sorted({validate_date_str(d, "done") for d in raw if d})
        with self._lock:
            row = self._conn.execute("SELECT repeat_rule FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if row is None:
                return None
            if row["repeat_rule"] == "none":
                raise ValueError("history can only be added to recurring tasks")
            now_iso = utc_now_iso(self._now())
            self._conn.executemany(
                "INSERT OR IGNORE INTO task_completions (task_id, logical_date, completed_at) VALUES (?, ?, ?)",
                [(task_id, d, now_iso) for d in days],
            )
            self._conn.commit()
        return self._task_on(task_id, None)

    def toggle_task(
        self,
        task_id: str,
        date_override: str | None = None,
        desired_completed: bool | None = None,
        duration_min: int | None = None,
        clear_subtasks: bool = True,
    ) -> dict[str, Any] | None:
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        target_date = date.fromisoformat(target_str)
        now_iso = utc_now_iso(self._now())
        if duration_min is not None:
            if isinstance(duration_min, bool) or not isinstance(duration_min, int) or not (0 <= duration_min <= 1440):
                raise ValueError("duration_min must be an integer 0..1440")

        with self._lock:
            row = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if row is None:
                return None

            default_dur = int(row["default_duration_min"] or 0)
            if row["repeat_rule"] != "none":
                existing = self._conn.execute(
                    "SELECT completed_at, duration_min FROM task_completions WHERE task_id = ? AND logical_date = ?",
                    (task_id, target_str),
                ).fetchone()
                currently_done = existing is not None
                if desired_completed is None:
                    new_done = True if duration_min is not None else (not currently_done)
                else:
                    new_done = bool(desired_completed)
                if new_done and not currently_done:
                    eff_dur = duration_min if duration_min is not None else default_dur
                    self._conn.execute(
                        "DELETE FROM task_skips WHERE task_id = ? AND logical_date = ?",
                        (task_id, target_str),
                    )
                    self._conn.execute(
                        "INSERT INTO task_completions (task_id, logical_date, completed_at, duration_min) "
                        "VALUES (?, ?, ?, ?)",
                        (task_id, target_str, now_iso, eff_dur),
                    )
                elif new_done and currently_done and duration_min is not None:
                    self._conn.execute(
                        "UPDATE task_completions SET duration_min = ? WHERE task_id = ? AND logical_date = ?",
                        (duration_min, task_id, target_str),
                    )
                elif not new_done and currently_done:
                    self._conn.execute(
                        "DELETE FROM task_completions WHERE task_id = ? AND logical_date = ?",
                        (task_id, target_str),
                    )
                    if clear_subtasks:
                        self._conn.execute(
                            "DELETE FROM subtask_checks WHERE logical_date = ? AND subtask_id IN "
                            "(SELECT id FROM task_subtasks WHERE task_id = ?)",
                            (target_str, task_id),
                        )
                self._conn.commit()
                comp = self._conn.execute(
                    "SELECT completed_at, duration_min FROM task_completions WHERE task_id = ? AND logical_date = ?",
                    (task_id, target_str),
                ).fetchone()
                comp_map = {task_id: (comp["completed_at"], int(comp["duration_min"] or 0))} if comp else {}
                return self._serialize_task(row, target_date, comp_map)
            else:
                currently_done = row["completed_date"] is not None
                if desired_completed is None:
                    new_done = True if duration_min is not None else (not currently_done)
                else:
                    new_done = bool(desired_completed)
                if new_done:
                    comp_date = row["completed_date"] or target_str
                    comp_at = row["completed_at"] or now_iso
                    dur = (
                        duration_min
                        if duration_min is not None
                        else (int(row["duration_min"] or 0) if currently_done else default_dur)
                    )
                    skip_date = None
                else:
                    comp_date = None
                    comp_at = None
                    dur = 0
                    skip_date = row["skipped_date"]
                    if currently_done and clear_subtasks:
                        self._conn.execute(
                            "DELETE FROM subtask_checks WHERE logical_date = ? AND subtask_id IN "
                            "(SELECT id FROM task_subtasks WHERE task_id = ?)",
                            (ONE_OFF_CHECK_KEY, task_id),
                        )
                self._conn.execute(
                    "UPDATE tasks SET completed_date = ?, completed_at = ?, skipped_date = ?, duration_min = ?, updated_at = ? WHERE id = ?",
                    (comp_date, comp_at, skip_date, dur, now_iso, task_id),
                )
                self._conn.commit()
                updated = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
                return self._serialize_task(updated, target_date, {})

    def skip_task(
        self,
        task_id: str,
        date_override: str | None = None,
        desired_skipped: bool | None = None,
    ) -> dict[str, Any] | None:
        """Marks (or clears) a task as explicitly Skipped / Not Done (✕) on a logical day."""
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        target_date = date.fromisoformat(target_str)
        now_iso = utc_now_iso(self._now())

        with self._lock:
            row = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if row is None:
                return None

            if row["repeat_rule"] != "none":
                currently_skipped = (
                    self._conn.execute(
                        "SELECT 1 FROM task_skips WHERE task_id = ? AND logical_date = ?",
                        (task_id, target_str),
                    ).fetchone()
                    is not None
                )
                new_skipped = (not currently_skipped) if desired_skipped is None else bool(desired_skipped)
                if new_skipped:
                    self._conn.execute(
                        "DELETE FROM task_completions WHERE task_id = ? AND logical_date = ?",
                        (task_id, target_str),
                    )
                    self._conn.execute(
                        "DELETE FROM subtask_checks WHERE logical_date = ? AND subtask_id IN "
                        "(SELECT id FROM task_subtasks WHERE task_id = ?)",
                        (target_str, task_id),
                    )
                    self._conn.execute(
                        "INSERT OR REPLACE INTO task_skips (task_id, logical_date, skipped_at) VALUES (?, ?, ?)",
                        (task_id, target_str, now_iso),
                    )
                else:
                    self._conn.execute(
                        "DELETE FROM task_skips WHERE task_id = ? AND logical_date = ?",
                        (task_id, target_str),
                    )
                self._conn.commit()
                comp = self._conn.execute(
                    "SELECT completed_at, duration_min FROM task_completions WHERE task_id = ? AND logical_date = ?",
                    (task_id, target_str),
                ).fetchone()
                comp_map = {task_id: (comp["completed_at"], int(comp["duration_min"] or 0))} if comp else {}
                return self._serialize_task(row, target_date, comp_map)
            else:
                currently_skipped = row["skipped_date"] is not None
                new_skipped = (not currently_skipped) if desired_skipped is None else bool(desired_skipped)
                if new_skipped:
                    self._conn.execute(
                        "DELETE FROM subtask_checks WHERE logical_date = ? AND subtask_id IN "
                        "(SELECT id FROM task_subtasks WHERE task_id = ?)",
                        (ONE_OFF_CHECK_KEY, task_id),
                    )
                    self._conn.execute(
                        "UPDATE tasks SET completed_date = NULL, completed_at = NULL, duration_min = 0, "
                        "skipped_date = ?, updated_at = ? WHERE id = ?",
                        (target_str, now_iso, task_id),
                    )
                else:
                    self._conn.execute(
                        "UPDATE tasks SET skipped_date = NULL, updated_at = ? WHERE id = ?",
                        (now_iso, task_id),
                    )
                self._conn.commit()
                updated = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
                return self._serialize_task(updated, target_date, {})

    def delete_task(self, task_id: str) -> bool:
        with self._lock:
            cur = self._conn.execute("DELETE FROM tasks WHERE id = ?", (task_id,))
            self._conn.commit()
            return cur.rowcount > 0

    def get_summary(self, days: int = 7) -> dict[str, Any]:
        days = max(1, min(90, int(days)))
        settings = self.get_settings()
        info = compute_logical_day(self._now(), settings["timezone"], settings["day_start_hour"])
        start_day = info.logical_date - timedelta(days=days - 1)
        start_str = start_day.isoformat()
        end_str = info.logical_date_str

        with self._lock:
            rec_total = self._conn.execute(
                "SELECT COUNT(*) FROM tasks WHERE archived = 0 AND repeat_rule != 'none'"
            ).fetchone()[0]
            comp_counts = dict(
                self._conn.execute(
                    "SELECT logical_date, COUNT(*) FROM task_completions "
                    "WHERE logical_date BETWEEN ? AND ? GROUP BY logical_date",
                    (start_str, end_str),
                ).fetchall()
            )
            oneoff_counts = dict(
                self._conn.execute(
                    "SELECT completed_date, COUNT(*) FROM tasks "
                    "WHERE repeat_rule = 'none' AND completed_date BETWEEN ? AND ? GROUP BY completed_date",
                    (start_str, end_str),
                ).fetchall()
            )
            active_counters = self._conn.execute(
                "SELECT id, name, unit, target, direction FROM counters WHERE archived = 0 ORDER BY pinned DESC, sort_order ASC"
            ).fetchall()
            entry_sums = self._conn.execute(
                "SELECT counter_id, logical_date, COALESCE(SUM(amount), 0) AS total "
                "FROM counter_entries WHERE logical_date BETWEEN ? AND ? GROUP BY counter_id, logical_date",
                (start_str, end_str),
            ).fetchall()
            log_rows = self._conn.execute(
                "SELECT * FROM day_logs WHERE logical_date BETWEEN ? AND ? ORDER BY logged_at ASC, rowid ASC",
                (start_str, end_str),
            ).fetchall()
            rec_dur_rows = self._conn.execute(
                """
                SELECT tc.logical_date, tc.task_id, t.title, tc.duration_min
                FROM task_completions tc
                JOIN tasks t ON t.id = tc.task_id
                WHERE tc.logical_date BETWEEN ? AND ? AND tc.duration_min > 0
                ORDER BY tc.completed_at ASC
                """,
                (start_str, end_str),
            ).fetchall()
            oneoff_dur_rows = self._conn.execute(
                """
                SELECT completed_date AS logical_date, id AS task_id, title, duration_min
                FROM tasks
                WHERE repeat_rule = 'none' AND completed_date BETWEEN ? AND ? AND duration_min > 0
                ORDER BY completed_at ASC
                """,
                (start_str, end_str),
            ).fetchall()

        totals_map: dict[tuple[str, str], int] = {
            (r["counter_id"], r["logical_date"]): int(r["total"]) for r in entry_sums
        }
        logs_by_day: dict[str, list[dict[str, Any]]] = {}
        for r in log_rows:
            logs_by_day.setdefault(r["logical_date"], []).append(self._serialize_log(r))
        task_durs_by_day: dict[str, list[dict[str, Any]]] = {}
        for r in [*rec_dur_rows, *oneoff_dur_rows]:
            task_durs_by_day.setdefault(r["logical_date"], []).append(
                {"task_id": r["task_id"], "title": r["title"], "duration_min": int(r["duration_min"])}
            )
        time_by_day = self._compute_time_breakdown_range(start_str, end_str, include_items=False)
        items = []
        for offset in range(days):
            d = (start_day + timedelta(days=offset)).isoformat()
            c_summary = {
                c["id"]: {
                    "name": c["name"],
                    "unit": c["unit"],
                    "total": totals_map.get((c["id"], d), 0),
                    "target": c["target"],
                    "direction": c["direction"],
                }
                for c in active_counters
            }
            day_logs = logs_by_day.get(d, [])
            day_task_durs = task_durs_by_day.get(d, [])
            items.append(
                {
                    "logical_date": d,
                    "counters": c_summary,
                    "recurring_done": int(comp_counts.get(d, 0)),
                    "recurring_total": int(rec_total),
                    "oneoff_done": int(oneoff_counts.get(d, 0)),
                    "task_duration_min": sum(e["duration_min"] for e in day_task_durs),
                    "task_durations": day_task_durs,
                    "logs_count": len(day_logs),
                    "logs": day_logs,
                    "time_summary": time_by_day[d],
                }
            )
        return {"current_logical_date": end_str, "days": items}


def make_handler(store: DayShiftStore, api_token: str | None) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format: str, *args: Any) -> None:
            if os.environ.get("DAYSHIFT_QUIET") != "1":
                super().log_message(format, *args)

        def _send_json(self, status: int, body: Any) -> None:
            raw = json.dumps(body, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-DayShift-API", str(API_VERSION))
            self.end_headers()
            self.wfile.write(raw)

        def _send_task(self, task: dict[str, Any] | None, status: int = HTTPStatus.OK, what: str = "task") -> None:
            if task is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": f"{what} not found"})
            else:
                self._send_json(status, task)

        def _read_json(self) -> dict[str, Any]:
            length_hdr = self.headers.get("Content-Length")
            if not length_hdr:
                return {}
            length = int(length_hdr)
            if length > MAX_BODY_BYTES:
                raise OverflowError("Request body too large")
            if length <= 0:
                return {}
            raw = self.rfile.read(length)
            data = json.loads(raw.decode("utf-8"))
            if not isinstance(data, dict):
                raise ValueError("JSON body must be an object")
            return data

        def _authorized(self) -> bool:
            if not api_token:
                return True
            auth = self.headers.get("Authorization", "")
            if not auth.startswith("Bearer "):
                return False
            supplied = auth[7:].strip()
            return hmac.compare_digest(supplied, api_token)

        def _dispatch(self, method: str) -> None:
            parsed = urlparse(self.path)
            path = parsed.path.rstrip("/") or "/"
            qs = parse_qs(parsed.query)

            if method == "GET" and path == "/health":
                self._send_json(HTTPStatus.OK, {"ok": True, "service": "dayshift", "api_version": API_VERSION})
                return

            if not self._authorized():
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return

            try:
                if method == "GET" and path == "/api/today":
                    date_param = qs.get("date", [None])[0]
                    self._send_json(HTTPStatus.OK, store.get_today(date_param))
                    return

                # Tasks
                if method == "GET" and path == "/api/tasks":
                    inc = qs.get("include_archived", ["0"])[0] in ("1", "true", "yes")
                    self._send_json(HTTPStatus.OK, {"tasks": store.list_tasks(inc)})
                    return

                if method == "POST" and path == "/api/tasks":
                    data = self._read_json()
                    self._send_json(HTTPStatus.CREATED, store.create_task(data))
                    return

                if path.startswith("/api/tasks/"):
                    rest = path[len("/api/tasks/") :].split("/")
                    task_id = rest[0]
                    if len(rest) == 2 and rest[1] == "toggle" and method == "POST":
                        data = self._read_json()
                        desired = data.get("completed") if "completed" in data else None
                        duration_min = data.get("duration_min") if "duration_min" in data else None
                        updated = store.toggle_task(task_id, data.get("date"), desired, duration_min)
                        if updated is None:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "task not found"})
                        else:
                            self._send_json(HTTPStatus.OK, updated)
                        return
                    if len(rest) == 2 and rest[1] == "skip" and method == "POST":
                        data = self._read_json()
                        desired = data.get("skipped") if "skipped" in data else None
                        updated = store.skip_task(task_id, data.get("date"), desired)
                        if updated is None:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "task not found"})
                        else:
                            self._send_json(HTTPStatus.OK, updated)
                        return
                    if len(rest) == 2 and rest[1] == "subtasks" and method == "POST":
                        self._send_task(store.add_subtask(task_id, self._read_json()), HTTPStatus.CREATED)
                        return
                    if len(rest) == 2 and rest[1] == "history" and method == "POST":
                        self._send_task(store.add_task_history(task_id, self._read_json()))
                        return
                    if len(rest) == 1 and method == "GET":
                        self._send_task(store._task_on(task_id, qs.get("date", [None])[0]))
                        return
                    if len(rest) == 1 and method == "PATCH":
                        data = self._read_json()
                        updated = store.update_task(task_id, data)
                        if updated is None:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "task not found"})
                        else:
                            self._send_json(HTTPStatus.OK, updated)
                        return
                    if len(rest) == 1 and method == "DELETE":
                        if store.delete_task(task_id):
                            self._send_json(HTTPStatus.OK, {"deleted": task_id})
                        else:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "task not found"})
                        return

                # Subtasks: each call returns the parent task
                if path.startswith("/api/subtasks/"):
                    rest = path[len("/api/subtasks/") :].split("/")
                    subtask_id = rest[0]
                    if len(rest) == 2 and rest[1] == "toggle" and method == "POST":
                        data = self._read_json()
                        desired = data.get("done") if "done" in data else None
                        self._send_task(store.toggle_subtask(subtask_id, data.get("date"), desired), what="subtask")
                        return
                    if len(rest) == 1 and method == "PATCH":
                        self._send_task(store.update_subtask(subtask_id, self._read_json()), what="subtask")
                        return
                    if len(rest) == 1 and method == "DELETE":
                        self._send_task(store.delete_subtask(subtask_id), what="subtask")
                        return

                # General Numeric Counters
                if method == "GET" and path == "/api/counters":
                    date_param = qs.get("date", [None])[0]
                    inc = qs.get("include_archived", ["0"])[0] in ("1", "true", "yes")
                    self._send_json(HTTPStatus.OK, {"counters": store.get_counters(date_param, inc)})
                    return

                if method == "POST" and path == "/api/counters":
                    data = self._read_json()
                    self._send_json(HTTPStatus.CREATED, store.create_counter(data))
                    return

                if path.startswith("/api/counters/"):
                    rest = path[len("/api/counters/") :].split("/")
                    counter_id = rest[0]
                    if len(rest) == 2 and rest[1] == "entries" and method == "POST":
                        data = self._read_json()
                        res = store.add_counter_entry(counter_id, data)
                        if res is None:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "counter not found"})
                        else:
                            self._send_json(HTTPStatus.CREATED, res)
                        return
                    if len(rest) == 1 and method == "GET":
                        date_param = qs.get("date", [None])[0]
                        c = store.get_counter(counter_id, date_param)
                        if c is None:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "counter not found"})
                        else:
                            self._send_json(HTTPStatus.OK, c)
                        return
                    if len(rest) == 1 and method == "PATCH":
                        data = self._read_json()
                        updated = store.update_counter(counter_id, data)
                        if updated is None:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "counter not found"})
                        else:
                            self._send_json(HTTPStatus.OK, updated)
                        return
                    if len(rest) == 1 and method == "DELETE":
                        if store.delete_counter(counter_id):
                            self._send_json(HTTPStatus.OK, {"deleted": counter_id})
                        else:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "counter not found"})
                        return

                if path.startswith("/api/counter-entries/"):
                    entry_id = path[len("/api/counter-entries/") :]
                    if "/" not in entry_id and entry_id:
                        if method == "PATCH":
                            data = self._read_json()
                            res = store.update_counter_entry(entry_id, data)
                            if res is None:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "entry not found"})
                            else:
                                self._send_json(HTTPStatus.OK, res)
                            return
                        if method == "DELETE":
                            res = store.delete_counter_entry(entry_id)
                            if res is None:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "entry not found"})
                            else:
                                self._send_json(HTTPStatus.OK, res)
                            return

                if method == "GET" and path == "/api/logs":
                    date_param = qs.get("date", [None])[0]
                    days_param = qs.get("days", [None])[0]
                    days_val = int(days_param) if days_param is not None else None
                    tag_param = qs.get("tag", [None])[0]
                    self._send_json(HTTPStatus.OK, {"logs": store.get_logs(date_param, days_val, tag_param)})
                    return

                if method == "POST" and path == "/api/logs":
                    data = self._read_json()
                    self._send_json(HTTPStatus.CREATED, store.create_log(data))
                    return

                if path.startswith("/api/logs/"):
                    log_id = path[len("/api/logs/") :]
                    if "/" not in log_id and log_id:
                        if method == "PATCH":
                            data = self._read_json()
                            updated = store.update_log(log_id, data)
                            if updated is None:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "log not found"})
                            else:
                                self._send_json(HTTPStatus.OK, updated)
                            return
                        if method == "DELETE":
                            if store.delete_log(log_id):
                                self._send_json(HTTPStatus.OK, {"deleted": log_id})
                            else:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "log not found"})
                            return

                if method == "GET" and path == "/api/categories":
                    self._send_json(HTTPStatus.OK, {"categories": store.get_categories()})
                    return

                if method == "POST" and path == "/api/categories":
                    data = self._read_json()
                    self._send_json(HTTPStatus.CREATED, store.create_category(data))
                    return

                if path.startswith("/api/categories/"):
                    cat_key = path[len("/api/categories/") :]
                    if "/" not in cat_key and cat_key:
                        if method == "PATCH":
                            data = self._read_json()
                            updated = store.update_category(cat_key, data)
                            if updated is None:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "category not found"})
                            else:
                                self._send_json(HTTPStatus.OK, updated)
                            return
                        if method == "DELETE":
                            if store.delete_category(cat_key):
                                self._send_json(HTTPStatus.OK, {"deleted": cat_key})
                            else:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "category not found"})
                            return

                if method == "GET" and path == "/api/time/stats":
                    days = int(qs.get("days", ["14"])[0])
                    self._send_json(HTTPStatus.OK, store.get_time_stats(days))
                    return

                if method == "POST" and path == "/api/time/timer/start":
                    data = self._read_json()
                    self._send_json(HTTPStatus.OK, store.start_timer(data))
                    return

                if method == "POST" and path == "/api/time/timer/stop":
                    data = self._read_json()
                    self._send_json(HTTPStatus.OK, store.stop_timer(data))
                    return

                if method == "GET" and path == "/api/time":
                    date_param = qs.get("date", [None])[0]
                    days_param = qs.get("days", [None])[0]
                    days_val = int(days_param) if days_param is not None else None
                    self._send_json(
                        HTTPStatus.OK,
                        {
                            "active_timer": store.get_active_timer(),
                            "entries": store.get_time_entries(date_param, days_val),
                        },
                    )
                    return

                if method == "POST" and path == "/api/time":
                    data = self._read_json()
                    self._send_json(HTTPStatus.CREATED, store.create_time_entry(data))
                    return

                if path.startswith("/api/time/"):
                    entry_id = path[len("/api/time/") :]
                    if "/" not in entry_id and entry_id:
                        if method == "PATCH":
                            data = self._read_json()
                            updated = store.update_time_entry(entry_id, data)
                            if updated is None:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "time entry not found"})
                            else:
                                self._send_json(HTTPStatus.OK, updated)
                            return
                        if method == "DELETE":
                            if store.delete_time_entry(entry_id):
                                self._send_json(HTTPStatus.OK, {"deleted": entry_id})
                            else:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "time entry not found"})
                            return

                if method == "GET" and path == "/api/scorecard":
                    date_param = qs.get("date", [None])[0]
                    self._send_json(HTTPStatus.OK, store.get_scorecard(date_param))
                    return

                if method == "GET" and path == "/api/settings":
                    self._send_json(HTTPStatus.OK, store.get_settings())
                    return

                if method == "PATCH" and path == "/api/settings":
                    data = self._read_json()
                    self._send_json(HTTPStatus.OK, store.update_settings(data))
                    return

                if method == "GET" and path == "/api/summary":
                    days = int(qs.get("days", ["7"])[0])
                    self._send_json(HTTPStatus.OK, store.get_summary(days))
                    return

                self._send_json(HTTPStatus.NOT_FOUND, {"error": "not found"})
            except OverflowError as exc:
                self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": str(exc)})
            except (ValueError, json.JSONDecodeError, sqlite3.IntegrityError) as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
            except Exception as exc:  # pragma: no cover
                self._send_json(HTTPStatus.INTERNAL_SERVER_ERROR, {"error": f"internal error: {exc}"})

        def do_GET(self) -> None:
            self._dispatch("GET")

        def do_POST(self) -> None:
            self._dispatch("POST")

        def do_PATCH(self) -> None:
            self._dispatch("PATCH")

        def do_DELETE(self) -> None:
            self._dispatch("DELETE")

    return Handler


def main() -> None:
    db_path = os.environ.get("DAYSHIFT_DB", "./dayshift.db")
    token = os.environ.get("DAYSHIFT_TOKEN", "").strip()
    if not token and os.environ.get("DAYSHIFT_ALLOW_NO_AUTH") != "1":
        raise SystemExit("DAYSHIFT_TOKEN must be set (or set DAYSHIFT_ALLOW_NO_AUTH=1 for local dev)")
    host = os.environ.get("DAYSHIFT_HOST", "127.0.0.1")
    port = int(os.environ.get("DAYSHIFT_PORT", "8787"))
    default_tz = os.environ.get("DAYSHIFT_DEFAULT_TZ", "Europe/Riga")
    default_day_start = int(os.environ.get("DAYSHIFT_DEFAULT_DAY_START", "6"))

    store = DayShiftStore(db_path, default_tz=default_tz, default_day_start=default_day_start)
    server = ThreadingHTTPServer((host, port), make_handler(store, token or None))
    print(f"DayShift API listening on http://{host}:{port} (db={db_path}, tz={default_tz}, day_start={default_day_start}:00)")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        pass
    finally:
        server.server_close()
        store.close()


if __name__ == "__main__":
    main()
