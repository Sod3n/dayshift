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
import subprocess
import sys
from typing import Any
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

CONFIG_PATH = os.path.expanduser(os.environ.get("DAYSHIFT_CONFIG", "~/.dayshift/config.json"))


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
        with urlopen(req, timeout=15) as resp:
            return json.loads(resp.read().decode("utf-8"))
    except HTTPError as err:
        sys.exit(f"HTTP {err.code}: {err.read().decode('utf-8', errors='replace')}")


def main() -> None:
    p = argparse.ArgumentParser(description="DayShift CLI")
    sub = p.add_subparsers(dest="cmd", required=True)

    p_today = sub.add_parser("today", help="Get today's tasks and calories")
    p_today.add_argument("--date", help="Logical date YYYY-MM-DD")

    p_add = sub.add_parser("add-task", help="Create a task")
    p_add.add_argument("title")
    p_add.add_argument("--section", choices=["general", "before_sleep"], default="general")
    p_add.add_argument("--recurring", action="store_true")
    p_add.add_argument("--due", dest="due_date", help="Logical date YYYY-MM-DD")
    p_add.add_argument("--notes", default="")

    p_edit = sub.add_parser("edit-task", help="Edit a task")
    p_edit.add_argument("id")
    p_edit.add_argument("--title")
    p_edit.add_argument("--section", choices=["general", "before_sleep"])
    p_edit.add_argument("--recurring", choices=["true", "false"])
    p_edit.add_argument("--notes")
    p_edit.add_argument("--archive", action="store_true")

    p_toggle = sub.add_parser("toggle", help="Toggle task completion")
    p_toggle.add_argument("id")
    p_toggle.add_argument("--date")
    p_toggle.add_argument("--done", choices=["true", "false"])

    p_del = sub.add_parser("del-task", help="Delete a task")
    p_del.add_argument("id")

    p_cal = sub.add_parser("add-cal", help="Log calories")
    p_cal.add_argument("kcal", type=int)
    p_cal.add_argument("label", nargs="?", default="")
    p_cal.add_argument("--date")

    p_del_cal = sub.add_parser("del-cal", help="Delete a calorie entry")
    p_del_cal.add_argument("id")

    p_set = sub.add_parser("settings", help="Get or update settings")
    p_set.add_argument("--day-start", type=int)
    p_set.add_argument("--tz")
    p_set.add_argument("--target", type=int)

    p_sum = sub.add_parser("summary", help="Multi-day summary")
    p_sum.add_argument("--days", type=int, default=7)

    args = p.parse_args()
    if args.cmd == "today":
        res = api_call("GET", "/api/today", query={"date": args.date})
    elif args.cmd == "add-task":
        res = api_call(
            "POST",
            "/api/tasks",
            {
                "title": args.title,
                "section": args.section,
                "is_recurring": args.recurring,
                "due_date": args.due_date,
                "notes": args.notes,
            },
        )
    elif args.cmd == "edit-task":
        patch: dict[str, Any] = {}
        if args.title is not None:
            patch["title"] = args.title
        if args.section is not None:
            patch["section"] = args.section
        if args.recurring is not None:
            patch["is_recurring"] = args.recurring == "true"
        if args.notes is not None:
            patch["notes"] = args.notes
        if args.archive:
            patch["archived"] = True
        res = api_call("PATCH", f"/api/tasks/{args.id}", patch)
    elif args.cmd == "toggle":
        body: dict[str, Any] = {}
        if args.date:
            body["date"] = args.date
        if args.done is not None:
            body["completed"] = args.done == "true"
        res = api_call("POST", f"/api/tasks/{args.id}/toggle", body)
    elif args.cmd == "del-task":
        res = api_call("DELETE", f"/api/tasks/{args.id}")
    elif args.cmd == "add-cal":
        body = {"kcal": args.kcal}
        if args.label:
            body["label"] = args.label
        if args.date:
            body["date"] = args.date
        res = api_call("POST", "/api/calories", body)
    elif args.cmd == "del-cal":
        res = api_call("DELETE", f"/api/calories/{args.id}")
    elif args.cmd == "settings":
        patch = {}
        if args.day_start is not None:
            patch["day_start_hour"] = args.day_start
        if args.tz is not None:
            patch["timezone"] = args.tz
        if args.target is not None:
            patch["calorie_target"] = args.target
        res = api_call("PATCH", "/api/settings", patch) if patch else api_call("GET", "/api/settings")
    elif args.cmd == "summary":
        res = api_call("GET", "/api/summary", query={"days": args.days})
    else:
        sys.exit(2)

    print(json.dumps(res, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
