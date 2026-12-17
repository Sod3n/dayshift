# Notes for agents working with DayShift data

These apply to anyone reading or changing DayShift data through the API, the CLI
(`tools/dayshift-cli.py`) or the database.

## Tick times are rough

`completed_at`, and everything in a task's `ticked_times` (`usual`, `samples`, `log`), record when
a task was **ticked in the app**, not when it was **done**. Ticks often come hours later or
earlier: a shower taken before sleep gets ticked the next morning, and a forgotten task gets
ticked the next day. Every task carries `"rough": true` and an `about` text that says this.

- Don't work out a schedule, a routine, or when the user does something from tick times.
- Don't choose or change a task's `time_of_day` from them. The user picks `time_of_day`
  (morning, day, evening or anytime); ask if it's unclear.
- When you show tick times, call them tick times ("ticked 14:28"), not done times.
- A `log` entry whose `time` is null was ticked on another day (back-filled, imported, or ticked
  ahead), so it has no time for its own day at all.

## Limits: "can", not "must"

`min_gap_days` and `max_per_week` mark something the user *may* do once enough time has passed.
While `available` is false the task is waiting (`available_on` says from when). A waiting day is
neither done nor missed.
