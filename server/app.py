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
VALID_SECTIONS = ("general", "before_sleep")
VALID_REPEAT_RULES = ("none", "daily", "weekly")
VALID_DIRECTIONS = ("min", "max")
MAX_BODY_BYTES = 256 * 1024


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
                notes TEXT NOT NULL DEFAULT '',
                due_date TEXT,
                sort_order INTEGER NOT NULL DEFAULT 0,
                archived INTEGER NOT NULL DEFAULT 0 CHECK(archived IN (0, 1)),
                completed_date TEXT,
                completed_at TEXT,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS task_completions (
                task_id TEXT NOT NULL REFERENCES tasks(id) ON DELETE CASCADE,
                logical_date TEXT NOT NULL,
                completed_at TEXT NOT NULL,
                PRIMARY KEY (task_id, logical_date)
            );

            CREATE INDEX IF NOT EXISTS idx_completions_date ON task_completions(logical_date);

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

    def _compute_streak(self, task_id: str, repeat_rule: str, repeat_days: list[int], ref_date: date) -> int:
        rows = self._conn.execute(
            "SELECT logical_date FROM task_completions WHERE task_id = ? AND logical_date <= ? ORDER BY logical_date DESC",
            (task_id, ref_date.isoformat()),
        ).fetchall()
        dates = {date.fromisoformat(r["logical_date"]) for r in rows}
        if not dates:
            return 0
        streak = 0
        cursor = ref_date
        # If today is scheduled and not yet completed, allow streak to count from previous scheduled day
        if not self._task_scheduled_on(repeat_rule, repeat_days, cursor) or cursor not in dates:
            cursor -= timedelta(days=1)
        for _ in range(366):
            if self._task_scheduled_on(repeat_rule, repeat_days, cursor):
                if cursor in dates:
                    streak += 1
                else:
                    break
            cursor -= timedelta(days=1)
        return streak

    def _parse_repeat_days(self, raw: str) -> list[int]:
        try:
            arr = json.loads(raw)
            if isinstance(arr, list):
                return sorted({int(x) for x in arr if isinstance(x, int) and 1 <= x <= 7})
        except (ValueError, TypeError):
            pass
        return []

    def _serialize_task(
        self,
        row: sqlite3.Row,
        target_date: date,
        completion_map: dict[str, str],
    ) -> dict[str, Any]:
        repeat_rule = row["repeat_rule"]
        repeat_days = self._parse_repeat_days(row["repeat_days"])
        is_recurring = repeat_rule != "none"
        if is_recurring:
            completed_at = completion_map.get(row["id"])
            completed = completed_at is not None
            streak = self._compute_streak(row["id"], repeat_rule, repeat_days, target_date)
        else:
            completed = row["completed_date"] is not None
            completed_at = row["completed_at"]
            streak = 0
        return {
            "id": row["id"],
            "title": row["title"],
            "section": row["section"],
            "is_recurring": is_recurring,
            "repeat_rule": repeat_rule,
            "repeat_days": repeat_days,
            "list_name": row["list_name"],
            "priority": row["priority"],
            "notes": row["notes"],
            "due_date": row["due_date"],
            "sort_order": row["sort_order"],
            "archived": bool(row["archived"]),
            "completed": completed,
            "completed_date": target_date.isoformat() if (is_recurring and completed) else row["completed_date"],
            "completed_at": completed_at,
            "streak": streak,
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
        counter_id = str(payload.get("id") or "").strip() or uuid.uuid4().hex[:12]
        now_iso = utc_now_iso(self._now())

        with self._lock:
            self._conn.execute(
                """
                INSERT INTO counters
                    (id, name, unit, target, direction, quick_adds, pinned, sort_order, archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                """,
                (counter_id, name, unit, target, direction, json.dumps(quick_adds), pinned, sort_order, now_iso, now_iso),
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
            now_iso = utc_now_iso(self._now())
            self._conn.execute(
                """
                UPDATE counters
                SET name = ?, unit = ?, target = ?, direction = ?, quick_adds = ?,
                    pinned = ?, sort_order = ?, archived = ?, updated_at = ?
                WHERE id = ?
                """,
                (name, unit, target, direction, quick_adds_json, pinned, sort_order, archived, now_iso, counter_id),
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
                    CASE section WHEN 'before_sleep' THEN 0 ELSE 1 END,
                    priority DESC,
                    is_recurring DESC,
                    sort_order ASC,
                    created_at ASC
                """
            ).fetchall()
            comp_rows = self._conn.execute(
                "SELECT task_id, completed_at FROM task_completions WHERE logical_date = ?",
                (target_str,),
            ).fetchall()
            comp_map = {r["task_id"]: r["completed_at"] for r in comp_rows}

            tasks_out: list[dict[str, Any]] = []
            upcoming_count = 0
            for row in all_tasks:
                rule = row["repeat_rule"]
                if rule != "none":
                    rdays = self._parse_repeat_days(row["repeat_days"])
                    if self._task_scheduled_on(rule, rdays, target_date) or row["id"] in comp_map:
                        tasks_out.append(self._serialize_task(row, target_date, comp_map))
                else:
                    comp_date = row["completed_date"]
                    due = row["due_date"]
                    if comp_date is None and due is not None and due > current_date.isoformat():
                        upcoming_count += 1
                    if target_date == current_date:
                        include = (comp_date is None and (due is None or due <= target_str)) or (
                            comp_date == target_str
                        )
                    elif target_date < current_date:
                        include = (comp_date == target_str) or (comp_date is None and due == target_str)
                    else:
                        include = due == target_str
                    if include:
                        tasks_out.append(self._serialize_task(row, target_date, comp_map))

        counters = self.get_counters(target_str)
        return {
            "logical_date": target_str,
            "current_logical_date": info.logical_date_str,
            "is_today": target_date == current_date,
            "is_late_night": info.is_late_night if target_date == current_date else False,
            "next_reset_at": info.next_reset_at.isoformat(),
            "server_time": utc_now_iso(self._now()),
            "settings": settings,
            "counters": counters,
            "tasks": tasks_out,
            "upcoming_count": upcoming_count,
        }

    def list_tasks(self, include_archived: bool = False) -> list[dict[str, Any]]:
        info = self.current_day_info()
        with self._lock:
            where = "" if include_archived else "WHERE archived = 0"
            rows = self._conn.execute(
                f"SELECT * FROM tasks {where} ORDER BY section, priority DESC, is_recurring DESC, sort_order ASC, created_at ASC"
            ).fetchall()
            comp_rows = self._conn.execute(
                "SELECT task_id, completed_at FROM task_completions WHERE logical_date = ?",
                (info.logical_date_str,),
            ).fetchall()
            comp_map = {r["task_id"]: r["completed_at"] for r in comp_rows}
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

    def create_task(self, payload: dict[str, Any]) -> dict[str, Any]:
        title = str(payload.get("title", "")).strip()
        if not title:
            raise ValueError("title is required")
        section = str(payload.get("section", "general")).strip()
        if section not in VALID_SECTIONS:
            raise ValueError(f"section must be one of {VALID_SECTIONS}")
        repeat_rule, repeat_days, is_recurring = self._normalize_repeat(payload)
        list_name = str(payload.get("list_name", "")).strip()
        priority = int(payload.get("priority", 0))
        if not (0 <= priority <= 3):
            raise ValueError("priority must be 0..3")
        notes = str(payload.get("notes", "")).strip()
        due_date = validate_date_str(payload.get("due_date"), "due_date")
        if is_recurring:
            due_date = None
        sort_order = int(payload.get("sort_order", 0))
        now_iso = utc_now_iso(self._now())
        task_id = uuid.uuid4().hex[:12]

        with self._lock:
            self._conn.execute(
                """
                INSERT INTO tasks
                    (id, title, section, is_recurring, repeat_rule, repeat_days, list_name, priority,
                     notes, due_date, sort_order, archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                """,
                (
                    task_id, title, section, is_recurring, repeat_rule, json.dumps(repeat_days),
                    list_name, priority, notes, due_date, sort_order, now_iso, now_iso,
                ),
            )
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
            section = existing["section"]
            if "section" in payload:
                section = str(payload["section"]).strip()
                if section not in VALID_SECTIONS:
                    raise ValueError(f"section must be one of {VALID_SECTIONS}")
            repeat_rule, repeat_days, is_recurring = self._normalize_repeat(
                payload,
                existing_rule=existing["repeat_rule"],
                existing_days=self._parse_repeat_days(existing["repeat_days"]),
            )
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

            now_iso = utc_now_iso(self._now())
            self._conn.execute(
                """
                UPDATE tasks
                SET title = ?, section = ?, is_recurring = ?, repeat_rule = ?, repeat_days = ?,
                    list_name = ?, priority = ?, notes = ?, due_date = ?, sort_order = ?,
                    archived = ?, updated_at = ?
                WHERE id = ?
                """,
                (
                    title, section, is_recurring, repeat_rule, json.dumps(repeat_days),
                    list_name, priority, notes, due_date, sort_order, archived, now_iso, task_id,
                ),
            )
            self._conn.commit()
            row = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            info = self.current_day_info()
            comp = self._conn.execute(
                "SELECT completed_at FROM task_completions WHERE task_id = ? AND logical_date = ?",
                (task_id, info.logical_date_str),
            ).fetchone()
            comp_map = {task_id: comp["completed_at"]} if comp else {}
            return self._serialize_task(row, info.logical_date, comp_map)

    def toggle_task(
        self,
        task_id: str,
        date_override: str | None = None,
        desired_completed: bool | None = None,
    ) -> dict[str, Any] | None:
        info = self.current_day_info()
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        target_date = date.fromisoformat(target_str)
        now_iso = utc_now_iso(self._now())

        with self._lock:
            row = self._conn.execute("SELECT * FROM tasks WHERE id = ?", (task_id,)).fetchone()
            if row is None:
                return None

            if row["repeat_rule"] != "none":
                existing = self._conn.execute(
                    "SELECT completed_at FROM task_completions WHERE task_id = ? AND logical_date = ?",
                    (task_id, target_str),
                ).fetchone()
                currently_done = existing is not None
                new_done = (not currently_done) if desired_completed is None else bool(desired_completed)
                if new_done and not currently_done:
                    self._conn.execute(
                        "INSERT INTO task_completions (task_id, logical_date, completed_at) VALUES (?, ?, ?)",
                        (task_id, target_str, now_iso),
                    )
                elif not new_done and currently_done:
                    self._conn.execute(
                        "DELETE FROM task_completions WHERE task_id = ? AND logical_date = ?",
                        (task_id, target_str),
                    )
                self._conn.commit()
                comp = self._conn.execute(
                    "SELECT completed_at FROM task_completions WHERE task_id = ? AND logical_date = ?",
                    (task_id, target_str),
                ).fetchone()
                comp_map = {task_id: comp["completed_at"]} if comp else {}
                return self._serialize_task(row, target_date, comp_map)
            else:
                currently_done = row["completed_date"] is not None
                new_done = (not currently_done) if desired_completed is None else bool(desired_completed)
                comp_date = target_str if new_done else None
                comp_at = now_iso if new_done else None
                self._conn.execute(
                    "UPDATE tasks SET completed_date = ?, completed_at = ?, updated_at = ? WHERE id = ?",
                    (comp_date, comp_at, now_iso, task_id),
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

        totals_map: dict[tuple[str, str], int] = {
            (r["counter_id"], r["logical_date"]): int(r["total"]) for r in entry_sums
        }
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
            items.append(
                {
                    "logical_date": d,
                    "counters": c_summary,
                    "recurring_done": int(comp_counts.get(d, 0)),
                    "recurring_total": int(rec_total),
                    "oneoff_done": int(oneoff_counts.get(d, 0)),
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
            self.send_header("X-DayShift-API", "2")
            self.end_headers()
            self.wfile.write(raw)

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
                self._send_json(HTTPStatus.OK, {"ok": True, "service": "dayshift", "api_version": 2})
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
                        updated = store.toggle_task(task_id, data.get("date"), desired)
                        if updated is None:
                            self._send_json(HTTPStatus.NOT_FOUND, {"error": "task not found"})
                        else:
                            self._send_json(HTTPStatus.OK, updated)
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
