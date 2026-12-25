# DayShift

Personal Android tasks with checklists and streaks, plus general daily numeric counters with a customizable day rollover (default **6:00 AM** local time) instead of midnight.

- **No midnight cutoff:** At 2:30 AM it is still your current day—bedtime tasks stay active and late-night counter entries (calories, water, protein, etc.) log to the right day until 6:00 AM.
- **General numeric counters:** Create any daily counter with custom unit, target, direction (`min` goal or `max` limit), quick-add buttons, entry log, and home-screen widget pinning.
- **Quick Log / daily notes:** Jot arbitrary activities, hobbies, obsessions, or notes for any logical day with optional `#tag` and minutes (accessible from both the app and the widget's `+ Log` button).
- **Flexible tasks:** one-off / daily / weekly-by-weekday recurrence, lists/tags, and priority levels, grouped by time of day (Morning, Day, Evening, or Anytime); a group with nothing left to do folds away.
- **Limits for things you can do, not must:** at least N days between times and at most N times in 7 days (e.g. every 2–3 days, max 3 a week); until then the task shows when it's ready.
- **Subtasks:** checklist items you can tick one by one (per day for recurring tasks); ticking the last one completes the task.
- **Progress:** current streak, best streak, total completions and the last 28 days for every recurring task, optional per-completion duration (minutes spent, with rolling average & log), plus a rough log of when you tick it (tick time, not when it was done) and the usual tick time.
- **Interactive Android home-screen widget:** Scrollable checklist grouped by time of day with 1-tap check-off (subtasks too), ‹ › to tick yesterday or tomorrow (back to today after 5 minutes), pinned counters in a folding group at the top of the list (one summary line until opened, then a row each with progress bar, quick-add and log buttons), and automatic refresh at your rollover hour.
- **In-app GitHub Releases auto-updater:** Pull new versions right inside the app with signature verification.
- **Clean REST API + CLI:** Zero-dependency Python + SQLite backend (`server/app.py`) so both the Android app and AI agents/scripts can read and edit tasks and counters.

## Install (Android)

1. Download the latest `DayShift-x.y.z.apk` from [Releases](https://github.com/Sod3n/dayshift/releases/latest) on your phone.
2. Open it and allow installs from that source once.
3. Future updates appear directly inside the app (**Update** banner or **Settings → Check for updates**).

## Building locally

Requires JDK 17 and Android SDK (API 34):

```sh
python3 -m unittest discover -s server -v
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

## Self-hosting the backend

`server/app.py` uses only the Python 3 standard library (`http.server`, `sqlite3`, `zoneinfo`). Deploy to an Ubuntu VPS with Caddy automatic HTTPS:

```sh
SSH_HOST=your-vps DOMAIN=your-host.example ./server/deploy/deploy.sh
```

## API overview

All `/api/*` endpoints require `Authorization: Bearer <DAYSHIFT_TOKEN>`:

- `GET /api/today[?date=YYYY-MM-DD]` — full logical day snapshot (tasks, counters, settings, next reset time)
- `GET/POST /api/tasks`, `GET/PATCH/DELETE /api/tasks/{id}`, `POST /api/tasks/{id}/toggle`
  - `POST /api/tasks/{id}/toggle` accepts optional `{"date"?, "completed"?, "duration_min"?}` (`0..1440`, `0` clears duration on a completed task)
  - task fields (API v7): `time_of_day` (`anytime`/`morning`/`day`/`evening`), `min_gap_days` 0..30 and `max_per_week` 0..7 (0 = off);
    read-only `available`, `available_on`, `duration_min`, `durations` (`avg`, `total`, `samples`, `log`), and `ticked_times` (`rough`, `about`, `usual`, `samples`, `log`)
  - **Tick times are rough.** `completed_at` and everything in `ticked_times` say when a task was *ticked*
    in the app, not when it was *done*: ticks often come hours later or earlier (a shower before sleep
    ticked the next morning). Never infer a schedule, routine or time of day from them; see `AGENTS.md`.
  - tasks carry `subtasks` (`[{id, title, done}]`), `streak`, `best_streak`, `total_done` and `recent` (last 28 days: `1` done, `0` missed, `-` not scheduled)
  - create/`PATCH` with `"subtasks": ["title", {"id": "…", "title": "…"}]` to set the whole checklist (known ids keep their checks)
- `POST /api/tasks/{id}/subtasks`, `PATCH/DELETE /api/subtasks/{id}`, `POST /api/subtasks/{id}/toggle` (`{"date"?, "done"?}`)
- `POST /api/tasks/{id}/history` — `{"done": ["YYYY-MM-DD", …]}` marks a recurring task done on past days (imports)
- `GET/POST /api/counters`, `GET/PATCH/DELETE /api/counters/{id}`
- `POST /api/counters/{id}/entries`, `PATCH/DELETE /api/counter-entries/{entry_id}`
- `GET/POST /api/logs`, `PATCH/DELETE /api/logs/{id}` — daily quick logs / notes (`text`, optional `tag`, `duration_min`, `date`; also included in `/api/today` and `/api/summary`)
- `GET/POST /api/time`, `PATCH/DELETE /api/time/{id}` — activity time entries (`category`: `work`/`development`/`physical`/`maintenance`/`personal`/`leisure`, `duration_min`, optional `note`, `date`)
- `POST /api/time/timer/start`, `POST /api/time/timer/stop` — live 1-tap activity timer (starting a new category automatically stops & logs the previous one)
- `GET /api/time/stats?days=14` — multi-day activity time rollups (`productive_min` = Work + Dev + Physical + Maintenance; `personal_min` separate; `leisure_min` separate; plus linked `time_category` counters & timed tasks)
- `GET /api/scorecard[?date=YYYY-MM-DD]` — rolling 7-day importance-weighted evaluation scorecard across tasks (`cadence`, `weekly_volume`, `flexible`) and counters (`weekly_budget`, `daily_strict`, `flexible`)
- `GET/PATCH /api/settings` — `day_start_hour` (0..12), `timezone`
- `GET /api/summary?days=7` — multi-day totals
