#!/usr/bin/env python3
"""DayShift backend API: custom day-cycle tasks & calorie counter (stdlib-only)."""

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
MAX_BODY_BYTES = 64 * 1024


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

            CREATE TABLE IF NOT EXISTS calorie_entries (
                id TEXT PRIMARY KEY,
                logical_date TEXT NOT NULL,
                kcal INTEGER NOT NULL,
                label TEXT NOT NULL DEFAULT '',
                logged_at TEXT NOT NULL
            );

            CREATE INDEX IF NOT EXISTS idx_calories_date ON calorie_entries(logical_date);
            """
        )
        defaults = {
            "day_start_hour": str(self.default_day_start),
            "timezone": self.default_tz,
            "calorie_target": "2000",
            "quick_calories": json.dumps([100, 200, 350, 500]),
        }
        for key, val in defaults.items():
            self._conn.execute(
                "INSERT OR IGNORE INTO settings (key, value) VALUES (?, ?)",
                (key, val),
            )
        self._conn.commit()

    def get_settings(self) -> dict[str, Any]:
        with self._lock:
            rows = dict(self._conn.execute("SELECT key, value FROM settings").fetchall())
        try:
            quick = json.loads(rows.get("quick_calories", "[100,200,350,500]"))
            if not isinstance(quick, list):
                quick = [100, 200, 350, 500]
            quick = [int(x) for x in quick if isinstance(x, (int, float)) and int(x) > 0][:8]
        except (ValueError, TypeError):
            quick = [100, 200, 350, 500]
        return {
            "day_start_hour": max(0, min(12, int(rows.get("day_start_hour", self.default_day_start)))),
            "timezone": parse_tz(rows.get("timezone", self.default_tz))[1],
            "calorie_target": max(100, int(rows.get("calorie_target", "2000"))),
            "quick_calories": quick or [100, 200, 350, 500],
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
        if "calorie_target" in patch:
            cal = patch["calorie_target"]
            if not isinstance(cal, int) or isinstance(cal, bool) or not (100 <= cal <= 20000):
                raise ValueError("calorie_target must be an integer between 100 and 20000")
            updates["calorie_target"] = str(cal)
        if "quick_calories" in patch:
            qc = patch["quick_calories"]
            if not isinstance(qc, list) or not qc or len(qc) > 8:
                raise ValueError("quick_calories must be a list of 1..8 positive integers")
            cleaned: list[int] = []
            for item in qc:
                if not isinstance(item, int) or isinstance(item, bool) or not (1 <= item <= 10000):
                    raise ValueError("quick_calories entries must be integers between 1 and 10000")
                cleaned.append(item)
            updates["quick_calories"] = json.dumps(cleaned)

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

    def _compute_streak(self, task_id: str, ref_date: date) -> int:
        rows = self._conn.execute(
            "SELECT logical_date FROM task_completions WHERE task_id = ? AND logical_date <= ? ORDER BY logical_date DESC",
            (task_id, ref_date.isoformat()),
        ).fetchall()
        dates = {date.fromisoformat(r["logical_date"]) for r in rows}
        if not dates:
            return 0
        cursor = ref_date if ref_date in dates else (ref_date - timedelta(days=1))
        streak = 0
        while cursor in dates:
            streak += 1
            cursor -= timedelta(days=1)
        return streak

    def _serialize_task(
        self,
        row: sqlite3.Row,
        target_date: date,
        completion_map: dict[str, str],
    ) -> dict[str, Any]:
        is_recurring = bool(row["is_recurring"])
        if is_recurring:
            completed_at = completion_map.get(row["id"])
            completed = completed_at is not None
            streak = self._compute_streak(row["id"], target_date)
        else:
            completed = row["completed_date"] is not None
            completed_at = row["completed_at"]
            streak = 0
        return {
            "id": row["id"],
            "title": row["title"],
            "section": row["section"],
            "is_recurring": is_recurring,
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
            for row in all_tasks:
                if row["is_recurring"]:
                    tasks_out.append(self._serialize_task(row, target_date, comp_map))
                else:
                    comp_date = row["completed_date"]
                    due = row["due_date"]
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

            cal_rows = self._conn.execute(
                "SELECT id, logical_date, kcal, label, logged_at FROM calorie_entries "
                "WHERE logical_date = ? ORDER BY logged_at ASC, rowid ASC",
                (target_str,),
            ).fetchall()

        entries = [dict(r) for r in cal_rows]
        total_kcal = sum(e["kcal"] for e in entries)
        target_kcal = settings["calorie_target"]

        return {
            "logical_date": target_str,
            "current_logical_date": info.logical_date_str,
            "is_today": target_date == current_date,
            "is_late_night": info.is_late_night if target_date == current_date else False,
            "next_reset_at": info.next_reset_at.isoformat(),
            "server_time": utc_now_iso(self._now()),
            "settings": settings,
            "tasks": tasks_out,
            "calories": {
                "logical_date": target_str,
                "total_kcal": total_kcal,
                "target_kcal": target_kcal,
                "remaining_kcal": target_kcal - total_kcal,
                "entries": entries,
            },
        }

    def list_tasks(self, include_archived: bool = False) -> list[dict[str, Any]]:
        info = self.current_day_info()
        with self._lock:
            where = "" if include_archived else "WHERE archived = 0"
            rows = self._conn.execute(
                f"SELECT * FROM tasks {where} ORDER BY section, is_recurring DESC, sort_order ASC, created_at ASC"
            ).fetchall()
            comp_rows = self._conn.execute(
                "SELECT task_id, completed_at FROM task_completions WHERE logical_date = ?",
                (info.logical_date_str,),
            ).fetchall()
            comp_map = {r["task_id"]: r["completed_at"] for r in comp_rows}
            return [self._serialize_task(r, info.logical_date, comp_map) for r in rows]

    def create_task(self, payload: dict[str, Any]) -> dict[str, Any]:
        title = str(payload.get("title", "")).strip()
        if not title:
            raise ValueError("title is required")
        section = str(payload.get("section", "general")).strip()
        if section not in VALID_SECTIONS:
            raise ValueError(f"section must be one of {VALID_SECTIONS}")
        is_recurring = 1 if bool(payload.get("is_recurring", False)) else 0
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
                INSERT INTO tasks (id, title, section, is_recurring, notes, due_date, sort_order, archived, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?)
                """,
                (task_id, title, section, is_recurring, notes, due_date, sort_order, now_iso, now_iso),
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
            is_recurring = existing["is_recurring"]
            if "is_recurring" in payload:
                is_recurring = 1 if bool(payload["is_recurring"]) else 0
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
                SET title = ?, section = ?, is_recurring = ?, notes = ?, due_date = ?,
                    sort_order = ?, archived = ?, updated_at = ?
                WHERE id = ?
                """,
                (title, section, is_recurring, notes, due_date, sort_order, archived, now_iso, task_id),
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

            if row["is_recurring"]:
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

    def get_calories(self, date_override: str | None = None) -> dict[str, Any]:
        settings = self.get_settings()
        info = compute_logical_day(self._now(), settings["timezone"], settings["day_start_hour"])
        target_str = validate_date_str(date_override, "date") or info.logical_date_str
        with self._lock:
            rows = self._conn.execute(
                "SELECT id, logical_date, kcal, label, logged_at FROM calorie_entries "
                "WHERE logical_date = ? ORDER BY logged_at ASC, rowid ASC",
                (target_str,),
            ).fetchall()
        entries = [dict(r) for r in rows]
        total = sum(e["kcal"] for e in entries)
        target = settings["calorie_target"]
        return {
            "logical_date": target_str,
            "total_kcal": total,
            "target_kcal": target,
            "remaining_kcal": target - total,
            "entries": entries,
        }

    def add_calorie(self, payload: dict[str, Any]) -> dict[str, Any]:
        kcal = payload.get("kcal")
        if not isinstance(kcal, int) or isinstance(kcal, bool) or kcal == 0 or abs(kcal) > 50000:
            raise ValueError("kcal must be a non-zero integer within ±50000")
        label = str(payload.get("label", "")).strip() or (f"+{kcal} kcal" if kcal > 0 else f"{kcal} kcal")
        info = self.current_day_info()
        target_str = validate_date_str(payload.get("date"), "date") or info.logical_date_str
        entry_id = uuid.uuid4().hex[:12]
        logged_at = utc_now_iso(self._now())

        with self._lock:
            self._conn.execute(
                "INSERT INTO calorie_entries (id, logical_date, kcal, label, logged_at) VALUES (?, ?, ?, ?, ?)",
                (entry_id, target_str, kcal, label, logged_at),
            )
            self._conn.commit()
        entry = {
            "id": entry_id,
            "logical_date": target_str,
            "kcal": kcal,
            "label": label,
            "logged_at": logged_at,
        }
        day_summary = self.get_calories(target_str)
        return {"entry": entry, "calories": day_summary}

    def update_calorie(self, entry_id: str, payload: dict[str, Any]) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute("SELECT * FROM calorie_entries WHERE id = ?", (entry_id,)).fetchone()
            if existing is None:
                return None
            kcal = existing["kcal"]
            if "kcal" in payload:
                val = payload["kcal"]
                if not isinstance(val, int) or isinstance(val, bool) or val == 0 or abs(val) > 50000:
                    raise ValueError("kcal must be a non-zero integer within ±50000")
                kcal = val
            label = existing["label"]
            if "label" in payload:
                label = str(payload["label"]).strip() or f"{kcal} kcal"
            logical_date = existing["logical_date"]
            if "date" in payload:
                logical_date = validate_date_str(payload["date"], "date") or logical_date
            self._conn.execute(
                "UPDATE calorie_entries SET kcal = ?, label = ?, logical_date = ? WHERE id = ?",
                (kcal, label, logical_date, entry_id),
            )
            self._conn.commit()
            updated = dict(self._conn.execute("SELECT * FROM calorie_entries WHERE id = ?", (entry_id,)).fetchone())
        return {"entry": updated, "calories": self.get_calories(logical_date)}

    def delete_calorie(self, entry_id: str) -> dict[str, Any] | None:
        with self._lock:
            existing = self._conn.execute("SELECT logical_date FROM calorie_entries WHERE id = ?", (entry_id,)).fetchone()
            if existing is None:
                return None
            logical_date = existing["logical_date"]
            self._conn.execute("DELETE FROM calorie_entries WHERE id = ?", (entry_id,))
            self._conn.commit()
        return {"deleted": entry_id, "calories": self.get_calories(logical_date)}

    def get_summary(self, days: int = 7) -> dict[str, Any]:
        days = max(1, min(90, int(days)))
        settings = self.get_settings()
        info = compute_logical_day(self._now(), settings["timezone"], settings["day_start_hour"])
        start_day = info.logical_date - timedelta(days=days - 1)
        start_str = start_day.isoformat()
        end_str = info.logical_date_str

        with self._lock:
            rec_total = self._conn.execute(
                "SELECT COUNT(*) FROM tasks WHERE archived = 0 AND is_recurring = 1"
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
                    "WHERE is_recurring = 0 AND completed_date BETWEEN ? AND ? GROUP BY completed_date",
                    (start_str, end_str),
                ).fetchall()
            )
            cal_totals = dict(
                self._conn.execute(
                    "SELECT logical_date, COALESCE(SUM(kcal), 0) FROM calorie_entries "
                    "WHERE logical_date BETWEEN ? AND ? GROUP BY logical_date",
                    (start_str, end_str),
                ).fetchall()
            )

        items = []
        for offset in range(days):
            d = (start_day + timedelta(days=offset)).isoformat()
            items.append(
                {
                    "logical_date": d,
                    "total_kcal": int(cal_totals.get(d, 0)),
                    "target_kcal": settings["calorie_target"],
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
            self.send_header("X-DayShift-API", "1")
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
                self._send_json(HTTPStatus.OK, {"ok": True, "service": "dayshift"})
                return

            if not self._authorized():
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return

            try:
                if method == "GET" and path == "/api/today":
                    date_param = qs.get("date", [None])[0]
                    self._send_json(HTTPStatus.OK, store.get_today(date_param))
                    return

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

                if method == "GET" and path == "/api/calories":
                    date_param = qs.get("date", [None])[0]
                    self._send_json(HTTPStatus.OK, store.get_calories(date_param))
                    return

                if method == "POST" and path == "/api/calories":
                    data = self._read_json()
                    self._send_json(HTTPStatus.CREATED, store.add_calorie(data))
                    return

                if path.startswith("/api/calories/"):
                    entry_id = path[len("/api/calories/") :]
                    if "/" not in entry_id and entry_id:
                        if method == "PATCH":
                            data = self._read_json()
                            res = store.update_calorie(entry_id, data)
                            if res is None:
                                self._send_json(HTTPStatus.NOT_FOUND, {"error": "entry not found"})
                            else:
                                self._send_json(HTTPStatus.OK, res)
                            return
                        if method == "DELETE":
                            res = store.delete_calorie(entry_id)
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
            except (ValueError, json.JSONDecodeError) as exc:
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
