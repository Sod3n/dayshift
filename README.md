# DayShift

Personal Android tasks, before-sleep checklist, and general daily numeric counters with a customizable day rollover (default **6:00 AM** local time) instead of midnight.

- **No midnight cutoff:** At 2:30 AM it is still your current day—before-sleep tasks stay active and late-night counter entries (calories, water, protein, etc.) log to the right day until 6:00 AM.
- **General numeric counters:** Create any daily counter with custom unit, target, direction (`min` goal or `max` limit), quick-add buttons, entry log, and home-screen widget pinning.
- **Flexible tasks:** `🌙 Before sleep` and `Tasks & Daily` sections, one-off / daily / weekly-by-weekday recurrence, lists/tags, and priority levels.
- **Interactive Android home-screen widget:** Scrollable checklist with 1-tap check-off, pinned counter progress bar + quick-add button, secondary pinned counters summary, and automatic refresh at your rollover hour.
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
- `GET/POST /api/tasks`, `PATCH/DELETE /api/tasks/{id}`, `POST /api/tasks/{id}/toggle`
- `GET/POST /api/counters`, `GET/PATCH/DELETE /api/counters/{id}`
- `POST /api/counters/{id}/entries`, `PATCH/DELETE /api/counter-entries/{entry_id}`
- `GET/PATCH /api/settings` — `day_start_hour` (0..12), `timezone`
- `GET /api/summary?days=7` — multi-day totals
