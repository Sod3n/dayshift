#!/usr/bin/env python3
"""CLI helper for DayShift API (for terminal use or AI agents).

Reads ~/.dayshift/config.json:
  {
    "url": "https://your-host.example",
    "token": "your-bearer-token",
    "proxy": "socks5h://127.0.0.1:10808"   // optional
  }
"""

from __future__ import annotations

import argparse
import json
import os
import ssl
import subprocess
import sys
from typing import Any
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

CONFIG_PATH = os.path.expanduser(os.environ.get("DAYSHIFT_CONFIG", "~/.dayshift/config.json"))


def ssl_context() -> ssl.SSLContext:
    try:
        import certifi  # type: ignore[import-not-found]
        return ssl.create_default_context(cafile=certifi.where())
    except Exception:
        if os.path.exists("/etc/ssl/cert.pem"):
            return ssl.create_default_context(cafile="/etc/ssl/cert.pem")
        return ssl.create_default_context()


def load_config() -> dict[str, str]:
    url = os.environ.get("DAYSHIFT_URL", "").strip()
    token = os.environ.get("DAYSHIFT_TOKEN", "").strip()
    proxy = os.environ.get("DAYSHIFT_PROXY", "").strip()
    if os.path.exists(CONFIG_PATH):
        with open(CONFIG_PATH, "r", encoding="utf-8") as f:
            cfg = json.load(f)
        url = url or str(cfg.get("url", "")).strip()
        token = token or str(cfg.get("token", "")).strip()
        proxy = proxy or str(cfg.get("proxy", "")).strip()
    if not url or not token:
        sys.exit(f"Missing url/token. Configure {CONFIG_PATH} or DAYSHIFT_URL/DAYSHIFT_TOKEN.")
    return {"url": url.rstrip("/"), "token": token, "proxy": proxy}


def api_call(method: str, path: str, body: dict[str, Any] | None = None, query: dict[str, Any] | None = None) -> Any:
    cfg = load_config()
    url = f"{cfg['url']}{path}"
    if query:
        filtered = {k: v for k, v in query.items() if v is not None}
        if filtered:
            url = f"{url}?{urlencode(filtered)}"

    if cfg["proxy"]:
        cmd = [
            "curl",
            "-sS",
            "--fail-with-body",
            "--proxy",
            cfg["proxy"],
            "-X",
            method,
            "-H",
            f"Authorization: Bearer {cfg['token']}",
            "-H",
            "Content-Type: application/json",
        ]
        if body is not None:
            cmd += ["-d", json.dumps(body)]
        cmd.append(url)
        proc = subprocess.run(cmd, capture_output=True, text=True)
        if proc.returncode != 0:
            sys.exit(f"API error ({proc.returncode}): {proc.stdout or proc.stderr}")
        return json.loads(proc.stdout)

    data = json.dumps(body).encode("utf-8") if body is not None else None
    req = Request(
        url,
        data=data,
        method=method,
        headers={
            "Authorization": f"Bearer {cfg['token']}",
            "Content-Type": "application/json",
        },
    )
    try:
        with urlopen(req, timeout=15, context=ssl_context()) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except HTTPError as err:
        sys.exit(f"HTTP {err.code}: {err.read().decode('utf-8', errors='replace')}")


def parse_csv_ints(s: str) -> list[int]:
    return [int(x.strip()) for x in s.split(",") if x.strip()]


def main() -> None:
    p = argparse.ArgumentParser(
        description="DayShift CLI",
        epilog="Tick times are ROUGH: completed_at and ticked_times say when a task was ticked in the "
        "app, not when it was done (a shower before sleep may be ticked the next morning). Never infer "
        "a schedule or time of day from them; time_of_day is the user's own choice.",
    )
    sub = p.add_subparsers(dest="cmd", required=True)

    p_today = sub.add_parser("today", help="Get today's tasks and counters")
    p_today.add_argument("--date", help="Logical date YYYY-MM-DD")

    p_tasks = sub.add_parser("tasks", help="List all tasks")
    p_tasks.add_argument("--all", action="store_true", help="Include archived")

    p_add = sub.add_parser("add-task", help="Create a task")
    p_add.add_argument("title")
    p_add.add_argument("--subtask", action="append", default=[], help="Checklist item; repeat for more")
    p_add.add_argument("--repeat", choices=["none", "daily", "weekly"], default="none")
    p_add.add_argument("--days", help="Comma-separated ISO weekdays 1=Mon..7=Sun for weekly repeat")
    p_add.add_argument("--list", dest="list_name", default="")
    p_add.add_argument("--priority", type=int, default=0, choices=[0, 1, 2, 3])
    p_add.add_argument("--due", dest="due_date", help="Logical date YYYY-MM-DD")
    p_add.add_argument("--notes", default="")
    p_add.add_argument("--time", choices=["anytime", "morning", "day", "evening"], default="anytime",
                       help="Time-of-day group")
    p_add.add_argument("--min-gap", type=int, default=0, help="Recurring: days that must pass since last done")
    p_add.add_argument("--max-week", type=int, default=0, help="Recurring: at most this many times in 7 days")
    p_add.add_argument("--time-category", default="",
                       help="Activity time category key for task durations")
    p_add.add_argument("--importance", choices=["core", "standard", "optional"], default="standard")
    p_add.add_argument("--eval-mode", choices=["cadence", "weekly_volume", "flexible"], default="cadence")
    p_add.add_argument("--weekly-target-min", type=int, default=0, help="Weekly minutes target for weekly_volume mode")
    p_add.add_argument("--default-min", dest="default_duration_min", type=int, default=0,
                       help="Default minutes logged automatically on 1-tap tick (0 = none)")

    p_edit = sub.add_parser("edit-task", help="Edit a task")
    p_edit.add_argument("id")
    p_edit.add_argument("--title")
    p_edit.add_argument("--subtask", action="append", help="Replace the checklist; repeat for each item")
    p_edit.add_argument("--repeat", choices=["none", "daily", "weekly"])
    p_edit.add_argument("--days")
    p_edit.add_argument("--list", dest="list_name")
    p_edit.add_argument("--priority", type=int, choices=[0, 1, 2, 3])
    p_edit.add_argument("--due", dest="due_date")
    p_edit.add_argument("--notes")
    p_edit.add_argument("--archive", action="store_true")
    p_edit.add_argument("--time", choices=["anytime", "morning", "day", "evening"], help="Time-of-day group")
    p_edit.add_argument("--min-gap", type=int, help="Recurring: days that must pass since last done (0 = off)")
    p_edit.add_argument("--max-week", type=int, help="Recurring: at most this many times in 7 days (0 = off)")
    p_edit.add_argument("--time-category",
                        help="Activity time category key for task durations (empty clears)")
    p_edit.add_argument("--importance", choices=["core", "standard", "optional"])
    p_edit.add_argument("--eval-mode", choices=["cadence", "weekly_volume", "flexible"])
    p_edit.add_argument("--weekly-target-min", type=int, help="Weekly minutes target for weekly_volume mode")
    p_edit.add_argument("--default-min", dest="default_duration_min", type=int,
                        help="Default minutes logged automatically on 1-tap tick (0 = none)")

    p_toggle = sub.add_parser("toggle", help="Toggle task completion (optionally with minutes spent)")
    p_toggle.add_argument("id")
    p_toggle.add_argument("--date")
    p_toggle.add_argument("--done", choices=["true", "false"])
    p_toggle.add_argument("--min", dest="duration_min", type=int, help="Optional minutes spent (0..1440; 0 clears)")

    p_skip = sub.add_parser("skip", help="Mark or clear a task as Skipped / Not Done (✕) for a day")
    p_skip.add_argument("id")
    p_skip.add_argument("--date")
    p_skip.add_argument("--skipped", choices=["true", "false"])

    p_del = sub.add_parser("del-task", help="Delete a task")
    p_del.add_argument("id")

    p_check = sub.add_parser("check", help="Toggle a subtask (checklist item)")
    p_check.add_argument("id", help="Subtask id")
    p_check.add_argument("--date")
    p_check.add_argument("--done", choices=["true", "false"])

    p_hist = sub.add_parser("history", help="Mark a recurring task done on past days")
    p_hist.add_argument("id")
    p_hist.add_argument("dates", nargs="+", help="YYYY-MM-DD logical dates")

    p_counters = sub.add_parser("counters", help="List numeric counters")
    p_counters.add_argument("--date")

    p_add_c = sub.add_parser("add-counter", help="Create a numeric counter")
    p_add_c.add_argument("name")
    p_add_c.add_argument("--unit", default="")
    p_add_c.add_argument("--target", type=int, default=0)
    p_add_c.add_argument("--direction", choices=["min", "max"], default="min")
    p_add_c.add_argument("--quick", help="Comma-separated quick-add amounts, e.g. 100,250,500")
    p_add_c.add_argument("--unpinned", action="store_true")
    p_add_c.add_argument("--time-category", default="",
                         help="Link minute counter entries to an activity time category key")
    p_add_c.add_argument("--importance", choices=["core", "standard", "optional"], default="standard")
    p_add_c.add_argument("--eval-mode", choices=["weekly_budget", "daily_strict", "flexible"])
    p_add_c.add_argument("--weekly-target", type=int, default=0)

    p_edit_c = sub.add_parser("edit-counter", help="Edit a numeric counter")
    p_edit_c.add_argument("id")
    p_edit_c.add_argument("--name")
    p_edit_c.add_argument("--unit")
    p_edit_c.add_argument("--target", type=int)
    p_edit_c.add_argument("--direction", choices=["min", "max"])
    p_edit_c.add_argument("--quick")
    p_edit_c.add_argument("--pinned", choices=["true", "false"])
    p_edit_c.add_argument("--time-category",
                          help="Link minute counter entries to an activity time category key (empty clears)")
    p_edit_c.add_argument("--importance", choices=["core", "standard", "optional"])
    p_edit_c.add_argument("--eval-mode", choices=["weekly_budget", "daily_strict", "flexible"])
    p_edit_c.add_argument("--weekly-target", type=int)

    p_del_c = sub.add_parser("del-counter", help="Delete a numeric counter")
    p_del_c.add_argument("id")

    p_log = sub.add_parser("log", help="Add an entry to a numeric counter")
    p_log.add_argument("counter_id")
    p_log.add_argument("amount", type=int)
    p_log.add_argument("label", nargs="?", default="")
    p_log.add_argument("--date")

    p_del_e = sub.add_parser("del-entry", help="Delete a counter entry")
    p_del_e.add_argument("id")

    p_logs = sub.add_parser("logs", help="List quick logs / daily notes")
    p_logs.add_argument("--date", help="Logical date YYYY-MM-DD")
    p_logs.add_argument("--days", type=int, help="Fetch last N days instead of a single day")
    p_logs.add_argument("--tag", help="Filter by tag")

    p_add_l = sub.add_parser("add-log", help="Add a quick log / note")
    p_add_l.add_argument("text")
    p_add_l.add_argument("--tag", default="")
    p_add_l.add_argument("--category", default="")
    p_add_l.add_argument("--min", dest="duration_min", type=int, default=0, help="Optional duration in minutes")
    p_add_l.add_argument("--date", help="Logical date YYYY-MM-DD")

    p_edit_l = sub.add_parser("edit-log", help="Edit a quick log / note")
    p_edit_l.add_argument("id")
    p_edit_l.add_argument("--text")
    p_edit_l.add_argument("--tag")
    p_edit_l.add_argument("--category")
    p_edit_l.add_argument("--min", dest="duration_min", type=int)
    p_edit_l.add_argument("--date")

    p_del_l = sub.add_parser("del-log", help="Delete a quick log / note")
    p_del_l.add_argument("id")

    p_set = sub.add_parser("settings", help="Get or update settings")
    p_set.add_argument("--day-start", type=int)
    p_set.add_argument("--tz")

    p_sum = sub.add_parser("summary", help="Multi-day summary")
    p_sum.add_argument("--days", type=int, default=7)

    p_time = sub.add_parser("time", help="List activity time entries and active timer")
    p_time.add_argument("--date", help="Logical date YYYY-MM-DD")
    p_time.add_argument("--days", type=int, help="Fetch last N days instead of a single day")

    p_add_t = sub.add_parser("add-time", help="Log minutes to an activity time category")
    p_add_t.add_argument("category")
    p_add_t.add_argument("duration_min", type=int)
    p_add_t.add_argument("note", nargs="?", default="")
    p_add_t.add_argument("--date", help="Logical date YYYY-MM-DD")

    p_del_t = sub.add_parser("del-time", help="Delete an activity time entry")
    p_del_t.add_argument("id")

    p_tstart = sub.add_parser("timer-start", help="Start (or switch) live activity timer")
    p_tstart.add_argument("category")
    p_tstart.add_argument("note", nargs="?", default="")

    p_tstop = sub.add_parser("timer-stop", help="Stop live activity timer and log elapsed minutes")
    p_tstop.add_argument("--discard", action="store_true", help="Stop without logging")
    p_tstop.add_argument("--note", help="Override note on the logged entry")

    p_tstats = sub.add_parser("time-stats", help="Multi-day activity time stats")
    p_tstats.add_argument("--days", type=int, default=14)

    p_sc = sub.add_parser("scorecard", help="Rolling 7-day importance & evaluation scorecard")
    p_sc.add_argument("--date", help="Logical date YYYY-MM-DD")

    sub.add_parser("categories", help="List activity time categories")
    p_add_cat = sub.add_parser("add-category", help="Create an activity category")
    p_add_cat.add_argument("name")
    p_add_cat.add_argument("--key", default="")
    p_add_cat.add_argument("--short", dest="short_label", default="")
    p_add_cat.add_argument("--desc", dest="description", default="")
    p_add_cat.add_argument("--color", dest="color_hex", default="#818CF8")
    p_add_cat.add_argument("--bucket", choices=["productive", "personal", "leisure"], default="productive")

    p_edit_cat = sub.add_parser("edit-category", help="Edit an activity category")
    p_edit_cat.add_argument("key")
    p_edit_cat.add_argument("--name")
    p_edit_cat.add_argument("--short", dest="short_label")
    p_edit_cat.add_argument("--desc", dest="description")
    p_edit_cat.add_argument("--color", dest="color_hex")
    p_edit_cat.add_argument("--bucket", choices=["productive", "personal", "leisure"])
    p_edit_cat.add_argument("--order", dest="sort_order", type=int)

    p_del_cat = sub.add_parser("del-category", help="Delete an activity category")
    p_del_cat.add_argument("key")

    args = p.parse_args()
    if args.cmd == "today":
        res = api_call("GET", "/api/today", query={"date": args.date})
    elif args.cmd == "tasks":
        res = api_call("GET", "/api/tasks", query={"include_archived": "1" if args.all else "0"})
    elif args.cmd == "add-task":
        body: dict[str, Any] = {
            "title": args.title,
            "repeat_rule": args.repeat,
            "list_name": args.list_name,
            "priority": args.priority,
            "due_date": args.due_date,
            "notes": args.notes,
            "subtasks": args.subtask,
            "time_of_day": args.time,
            "min_gap_days": args.min_gap,
            "max_per_week": args.max_week,
            "time_category": args.time_category,
            "importance": args.importance,
            "eval_mode": args.eval_mode,
            "weekly_target_min": args.weekly_target_min,
            "default_duration_min": args.default_duration_min,
        }
        if args.days:
            body["repeat_days"] = parse_csv_ints(args.days)
        res = api_call("POST", "/api/tasks", body)
    elif args.cmd == "edit-task":
        patch: dict[str, Any] = {}
        if args.title is not None:
            patch["title"] = args.title
        if args.subtask is not None:
            patch["subtasks"] = args.subtask
        if args.repeat is not None:
            patch["repeat_rule"] = args.repeat
        if args.days is not None:
            patch["repeat_days"] = parse_csv_ints(args.days)
        if args.list_name is not None:
            patch["list_name"] = args.list_name
        if args.priority is not None:
            patch["priority"] = args.priority
        if args.due_date is not None:
            patch["due_date"] = args.due_date
        if args.notes is not None:
            patch["notes"] = args.notes
        if args.archive:
            patch["archived"] = True
        if args.time is not None:
            patch["time_of_day"] = args.time
        if args.min_gap is not None:
            patch["min_gap_days"] = args.min_gap
        if args.max_week is not None:
            patch["max_per_week"] = args.max_week
        if args.time_category is not None:
            patch["time_category"] = args.time_category
        if args.importance is not None:
            patch["importance"] = args.importance
        if args.eval_mode is not None:
            patch["eval_mode"] = args.eval_mode
        if args.weekly_target_min is not None:
            patch["weekly_target_min"] = args.weekly_target_min
        if args.default_duration_min is not None:
            patch["default_duration_min"] = args.default_duration_min
        res = api_call("PATCH", f"/api/tasks/{args.id}", patch)
    elif args.cmd == "toggle":
        body = {}
        if args.date:
            body["date"] = args.date
        if args.done is not None:
            body["completed"] = args.done == "true"
        if args.duration_min is not None:
            body["duration_min"] = args.duration_min
        res = api_call("POST", f"/api/tasks/{args.id}/toggle", body)
    elif args.cmd == "skip":
        body = {}
        if args.date:
            body["date"] = args.date
        if args.skipped is not None:
            body["skipped"] = args.skipped == "true"
        res = api_call("POST", f"/api/tasks/{args.id}/skip", body)
    elif args.cmd == "del-task":
        res = api_call("DELETE", f"/api/tasks/{args.id}")
    elif args.cmd == "check":
        body = {}
        if args.date:
            body["date"] = args.date
        if args.done is not None:
            body["done"] = args.done == "true"
        res = api_call("POST", f"/api/subtasks/{args.id}/toggle", body)
    elif args.cmd == "history":
        res = api_call("POST", f"/api/tasks/{args.id}/history", {"done": args.dates})
    elif args.cmd == "counters":
        res = api_call("GET", "/api/counters", query={"date": args.date})
    elif args.cmd == "add-counter":
        body = {
            "name": args.name,
            "unit": args.unit,
            "target": args.target,
            "direction": args.direction,
            "pinned": not args.unpinned,
            "time_category": args.time_category,
            "importance": args.importance,
            "weekly_target": args.weekly_target,
        }
        if args.eval_mode is not None:
            body["eval_mode"] = args.eval_mode
        if args.quick:
            body["quick_adds"] = parse_csv_ints(args.quick)
        res = api_call("POST", "/api/counters", body)
    elif args.cmd == "edit-counter":
        patch = {}
        if args.name is not None:
            patch["name"] = args.name
        if args.unit is not None:
            patch["unit"] = args.unit
        if args.target is not None:
            patch["target"] = args.target
        if args.direction is not None:
            patch["direction"] = args.direction
        if args.quick is not None:
            patch["quick_adds"] = parse_csv_ints(args.quick)
        if args.pinned is not None:
            patch["pinned"] = args.pinned == "true"
        if args.time_category is not None:
            patch["time_category"] = args.time_category
        if args.importance is not None:
            patch["importance"] = args.importance
        if args.eval_mode is not None:
            patch["eval_mode"] = args.eval_mode
        if args.weekly_target is not None:
            patch["weekly_target"] = args.weekly_target
        res = api_call("PATCH", f"/api/counters/{args.id}", patch)
    elif args.cmd == "del-counter":
        res = api_call("DELETE", f"/api/counters/{args.id}")
    elif args.cmd == "log":
        body = {"amount": args.amount}
        if args.label:
            body["label"] = args.label
        if args.date:
            body["date"] = args.date
        res = api_call("POST", f"/api/counters/{args.counter_id}/entries", body)
    elif args.cmd == "del-entry":
        res = api_call("DELETE", f"/api/counter-entries/{args.id}")
    elif args.cmd == "logs":
        res = api_call("GET", "/api/logs", query={"date": args.date, "days": args.days, "tag": args.tag})
    elif args.cmd == "add-log":
        body = {"text": args.text, "tag": args.tag, "category": args.category, "duration_min": args.duration_min}
        if args.date:
            body["date"] = args.date
        res = api_call("POST", "/api/logs", body)
    elif args.cmd == "edit-log":
        patch = {}
        if args.text is not None:
            patch["text"] = args.text
        if args.tag is not None:
            patch["tag"] = args.tag
        if args.category is not None:
            patch["category"] = args.category
        if args.duration_min is not None:
            patch["duration_min"] = args.duration_min
        if args.date is not None:
            patch["date"] = args.date
        res = api_call("PATCH", f"/api/logs/{args.id}", patch)
    elif args.cmd == "del-log":
        res = api_call("DELETE", f"/api/logs/{args.id}")
    elif args.cmd == "settings":
        patch = {}
        if args.day_start is not None:
            patch["day_start_hour"] = args.day_start
        if args.tz is not None:
            patch["timezone"] = args.tz
        res = api_call("PATCH", "/api/settings", patch) if patch else api_call("GET", "/api/settings")
    elif args.cmd == "summary":
        res = api_call("GET", "/api/summary", query={"days": args.days})
    elif args.cmd == "time":
        res = api_call("GET", "/api/time", query={"date": args.date, "days": args.days})
    elif args.cmd == "add-time":
        body = {"category": args.category, "duration_min": args.duration_min}
        if args.note:
            body["note"] = args.note
        if args.date:
            body["date"] = args.date
        res = api_call("POST", "/api/time", body)
    elif args.cmd == "del-time":
        res = api_call("DELETE", f"/api/time/{args.id}")
    elif args.cmd == "timer-start":
        body = {"category": args.category}
        if args.note:
            body["note"] = args.note
        res = api_call("POST", "/api/time/timer/start", body)
    elif args.cmd == "timer-stop":
        body = {"discard": args.discard}
        if args.note is not None:
            body["note"] = args.note
        res = api_call("POST", "/api/time/timer/stop", body)
    elif args.cmd == "time-stats":
        res = api_call("GET", "/api/time/stats", query={"days": args.days})
    elif args.cmd == "scorecard":
        res = api_call("GET", "/api/scorecard", query={"date": args.date})
    elif args.cmd == "categories":
        res = api_call("GET", "/api/categories")
    elif args.cmd == "add-category":
        body = {
            "name": args.name,
            "key": args.key,
            "short_label": args.short_label,
            "description": args.description,
            "color_hex": args.color_hex,
            "bucket": args.bucket,
        }
        res = api_call("POST", "/api/categories", body)
    elif args.cmd == "edit-category":
        patch = {}
        if args.name is not None:
            patch["name"] = args.name
        if args.short_label is not None:
            patch["short_label"] = args.short_label
        if args.description is not None:
            patch["description"] = args.description
        if args.color_hex is not None:
            patch["color_hex"] = args.color_hex
        if args.bucket is not None:
            patch["bucket"] = args.bucket
        if args.sort_order is not None:
            patch["sort_order"] = args.sort_order
        res = api_call("PATCH", f"/api/categories/{args.key}", patch)
    elif args.cmd == "del-category":
        res = api_call("DELETE", f"/api/categories/{args.key}")
    else:
        sys.exit(2)

    print(json.dumps(res, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
