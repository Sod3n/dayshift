package app.dayshift

import app.dayshift.data.AppSettings
import app.dayshift.data.CounterItem
import app.dayshift.data.DayPart
import app.dayshift.data.DayShiftJson
import app.dayshift.data.DaySnapshot
import app.dayshift.data.DurationLogEntry
import app.dayshift.data.Subtask
import app.dayshift.data.TaskGroup
import app.dayshift.data.TaskItem
import app.dayshift.data.TickLogEntry
import app.dayshift.data.foldedCountersSummary
import app.dayshift.data.formatCompactCount
import app.dayshift.data.groupTasks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    @Test
    fun roundTripsDaySnapshotWithGeneralCounters() {
        val raw = """
            {
              "logical_date": "2026-12-16",
              "current_logical_date": "2026-12-16",
              "is_today": true,
              "is_late_night": true,
              "next_reset_at": "2026-12-17T06:00:00+02:00",
              "upcoming_count": 2,
              "settings": {
                "day_start_hour": 6,
                "timezone": "Europe/Riga"
              },
              "counters": [
                {
                  "id": "calories",
                  "name": "Calories",
                  "unit": "kcal",
                  "target": 2100,
                  "direction": "max",
                  "quick_adds": [100, 250, 500],
                  "pinned": true,
                  "sort_order": 0,
                  "logical_date": "2026-12-16",
                  "total": 1450,
                  "remaining": 650,
                  "entries": [
                    {
                      "id": "c1",
                      "counter_id": "calories",
                      "logical_date": "2026-12-16",
                      "amount": 350,
                      "label": "Late yogurt",
                      "logged_at": "2026-12-17T00:30:00Z"
                    }
                  ]
                },
                {
                  "id": "water",
                  "name": "Water",
                  "unit": "ml",
                  "target": 2500,
                  "direction": "min",
                  "quick_adds": [250, 500],
                  "pinned": true,
                  "sort_order": 1,
                  "logical_date": "2026-12-16",
                  "total": 1500,
                  "remaining": 1000,
                  "entries": []
                }
              ],
              "tasks": [
                {
                  "id": "t1",
                  "title": "Brush teeth",
                  "section": "before_sleep",
                  "is_recurring": true,
                  "repeat_rule": "daily",
                  "repeat_days": [],
                  "list_name": "Routine",
                  "priority": 2,
                  "notes": "",
                  "sort_order": 0,
                  "completed": false,
                  "streak": 3,
                  "best_streak": 9,
                  "total_done": 40,
                  "recent": "1101111-",
                  "subtasks": [
                    {"id": "s1", "title": "Floss", "done": true},
                    {"id": "s2", "title": "Brush", "done": false}
                  ]
                },
                {
                  "id": "t2",
                  "title": "Gym",
                  "section": "general",
                  "is_recurring": true,
                  "repeat_rule": "weekly",
                  "repeat_days": [1, 3, 5],
                  "list_name": "Health",
                  "priority": 1,
                  "notes": "Legs",
                  "sort_order": 1,
                  "completed": true,
                  "streak": 4
                }
              ],
              "logs": [
                {
                  "id": "l1",
                  "logical_date": "2026-12-16",
                  "text": "Cosplay makeup test",
                  "tag": "cosplay",
                  "duration_min": 45,
                  "logged_at": "2026-12-16T18:10:00Z"
                }
              ]
            }
        """.trimIndent()

        val parsed = DayShiftJson.parseDaySnapshot(raw)
        assertEquals("2026-12-16", parsed.logicalDate)
        assertTrue(parsed.isLateNight)
        assertEquals(6, parsed.settings.dayStartHour)
        assertEquals(2, parsed.counters.size)
        assertEquals(1, parsed.logs.size)
        assertEquals("Cosplay makeup test", parsed.logs[0].text)
        assertEquals("cosplay", parsed.logs[0].tag)
        assertEquals(45, parsed.logs[0].durationMin)
        assertEquals("650 left", parsed.counters[0].statusLabel())
        assertEquals("1000 to go", parsed.counters[1].statusLabel())
        assertEquals(listOf(1, 3, 5), parsed.tasks[1].repeatDays)
        val teeth = parsed.tasks[0]
        assertEquals(9, teeth.bestStreak)
        assertEquals(40, teeth.totalDone)
        assertEquals("1101111-", teeth.recent)
        assertEquals(listOf("Floss", "Brush"), teeth.subtasks.map { it.title })
        assertEquals(1, teeth.subtasksDone)
        assertTrue(parsed.tasks[1].subtasks.isEmpty())

        val reparsed = DayShiftJson.parseDaySnapshot(DayShiftJson.toJson(parsed))
        assertEquals(parsed, reparsed)
    }

    @Test
    fun checkingLastSubtaskCompletesTaskAndUncheckingReopensIt() {
        val task = TaskItem(
            id = "t",
            title = "Stretching",
            isRecurring = true,
            subtasks = listOf(Subtask("a", "Pancake", done = true), Subtask("b", "Cat-cow")),
        )
        val allDone = task.withSubtaskToggled("b")
        assertTrue(allDone.completed)
        assertTrue(allDone.subtasks.all { it.done })

        val reopened = allDone.withSubtaskToggled("a")
        assertFalse(reopened.completed)

        // A task completed by hand with open subtasks stays completed when one is checked
        val manual = task.copy(completed = true, subtasks = listOf(Subtask("a", "x"), Subtask("b", "y")))
        assertTrue(manual.withSubtaskToggled("a").completed)
        assertEquals(task, task.withSubtaskToggled("missing"))
    }

    @Test
    fun groupsTasksByTimeOfDayWithWaitingAndDoneLast() {
        fun t(id: String, part: String, completed: Boolean = false, available: Boolean = true, sort: Int = 0) =
            TaskItem(id = id, title = id, isRecurring = true, timeOfDay = part, completed = completed,
                available = available, sortOrder = sort)
        val groups = groupTasks(
            listOf(
                t("enema", "", available = false),
                t("teeth", "evening"),
                t("popo", "", completed = true),
                t("tortoise", "", sort = 5),
                t("stretch", "morning", completed = true),
            )
        )
        assertEquals(listOf(DayPart.MORNING, DayPart.EVENING, DayPart.ANYTIME), groups.map { it.part })
        val anytime = groups.last()
        // Open first, then waiting, then done; waiting doesn't count in n/m
        assertEquals(listOf("tortoise", "enema", "popo"), anytime.tasks.map { it.id })
        assertEquals(1, anytime.doneCount)
        assertEquals(2, anytime.activeCount)
        assertFalse(anytime.allDone)
        assertTrue(groups.first().allDone)
        // Only waiting and done left: nothing to do, so the group folds
        assertTrue(TaskGroup(DayPart.ANYTIME, listOf(t("e", "", available = false), t("p", "", completed = true))).allDone)
        assertEquals(DayPart.ANYTIME, DayPart.of("nonsense"))
    }

    @Test
    fun readyOnAndDoneTimeLabels() {
        assertEquals("Ready tomorrow", DayShiftJson.formatReadyOn("2026-12-18", "2026-12-17"))
        assertEquals("Ready Sat", DayShiftJson.formatReadyOn("2026-12-19", "2026-12-17"))
        assertEquals("Ready Dec 28", DayShiftJson.formatReadyOn("2026-12-28", "2026-12-17"))

        val settings = AppSettings(dayStartHour = 6, timezone = "Asia/Krasnoyarsk")
        // 07:28Z is 14:28 in Krasnoyarsk on the 17th
        assertEquals("14:28", DayShiftJson.tickTimeOnDay("2026-12-17T07:28:41Z", "2026-12-17", settings))
        // 03:00 local on the 18th is still the 17th's day (before 6 AM)
        assertEquals("03:00", DayShiftJson.tickTimeOnDay("2026-12-17T20:00:00Z", "2026-12-17", settings))
        // Ticked on the 17th for the 16th (back-filled): no real time
        assertEquals(null, DayShiftJson.tickTimeOnDay("2026-12-17T07:28:41Z", "2026-12-16", settings))
        assertEquals(null, DayShiftJson.tickTimeOnDay(null, "2026-12-17", settings))
    }

    @Test
    fun parsesRoughTickTimes() {
        val task = DayShiftJson.parseTask(
            org.json.JSONObject(
                """
                {"id": "s", "title": "Shower", "repeat_rule": "daily",
                 "ticked_times": {"rough": true, "about": "...", "usual": "23:40", "samples": 4,
                   "log": [{"date": "2026-12-17", "time": "15:01"}, {"date": "2026-12-15", "time": null}]}}
                """
            )
        )
        assertEquals("23:40", task.usualTickTime)
        assertEquals(4, task.tickTimeSamples)
        assertEquals(listOf(TickLogEntry("2026-12-17", "15:01"), TickLogEntry("2026-12-15", null)), task.tickLog)
        val back = DayShiftJson.parseTask(org.json.JSONObject(DayShiftJson.toJson(
            app.dayshift.data.DaySnapshot("2026-12-17", "2026-12-17", true, false, "", AppSettings(), emptyList(), listOf(task))
        )).getJSONArray("tasks").getJSONObject(0))
        assertEquals(task, back)
    }

    @Test
    fun parsesAndFormatsTaskDurations() {
        val task = DayShiftJson.parseTask(
            org.json.JSONObject(
                """
                {"id": "r", "title": "Room cleaning", "repeat_rule": "daily",
                 "completed": true, "duration_min": 25,
                 "durations": {"avg": 23, "total": 45, "samples": 2,
                   "log": [{"date": "2026-12-21", "duration_min": 25}, {"date": "2026-12-14", "duration_min": 20}]}}
                """
            )
        )
        assertEquals(25, task.durationMin)
        assertEquals(23, task.avgDurationMin)
        assertEquals(45, task.totalDurationMin)
        assertEquals(2, task.durationSamples)
        assertEquals(
            listOf(DurationLogEntry("2026-12-21", 25), DurationLogEntry("2026-12-14", 20)),
            task.durationLog,
        )
        assertEquals("25m", DayShiftJson.formatDuration(25))
        assertEquals("1h", DayShiftJson.formatDuration(60))
        assertEquals("1h 15m", DayShiftJson.formatDuration(75))
        assertEquals("", DayShiftJson.formatDuration(0))

        val back = DayShiftJson.parseTask(org.json.JSONObject(DayShiftJson.toJson(
            app.dayshift.data.DaySnapshot("2026-12-21", "2026-12-21", true, false, "", AppSettings(), emptyList(), listOf(task))
        )).getJSONArray("tasks").getJSONObject(0))
        assertEquals(task, back)
    }

    @Test
    fun formatsCompactWidgetCountersAndFoldedSummary() {
        assertEquals("0", formatCompactCount(0))
        assertEquals("250", formatCompactCount(250))
        assertEquals("1k", formatCompactCount(1000))
        assertEquals("1.5k", formatCompactCount(1500))
        assertEquals("2k", formatCompactCount(2000))
        assertEquals("1250", formatCompactCount(1250))
        assertEquals("12.5k", formatCompactCount(12500))

        val cal = CounterItem(id = "c", name = "Calories", unit = "kcal", target = 1500, direction = "max", total = 500, remaining = 1000)
        val water = CounterItem(id = "w", name = "Water", unit = "ml", target = 2000, direction = "min", total = 2000, remaining = 0)
        val fibre = CounterItem(id = "f", name = "Fibre", unit = "g", target = 25, direction = "min", total = 10, remaining = 15)
        val energy = CounterItem(id = "e", name = "Day energy (1-3)", unit = "lvl", target = 0, total = 2)

        assertEquals("500/1.5k", cal.compactWidgetValue())
        assertEquals("2k/2k ml ✓", water.compactWidgetValue())
        assertEquals("10/25 g", fibre.compactWidgetValue())
        assertEquals("2 lvl", energy.compactWidgetValue())
        assertEquals("Day energy", energy.shortName)
        assertEquals(
            "Calories 500/1.5k · Water 2k/2k · Fibre 10/25 · Day energy 2",
            foldedCountersSummary(listOf(cal, water, fibre, energy)),
        )
    }

    @Test
    fun parsesTimeStatsAndRoundTripsActivityTimeInSnapshot() {
        val rawStats = """
            {
              "current_logical_date": "2026-12-25",
              "days_count": 2,
              "active_timer": {"category": "leisure", "started_at": "2026-12-25T08:00:00Z", "note": "Manhwa"},
              "totals": {
                "by_category": {"work": 120, "development": 45, "physical": 30, "maintenance": 15, "personal": 60, "leisure": 90},
                "productive_min": 210,
                "personal_min": 60,
                "leisure_min": 90,
                "logged_min": 360
              },
              "days": [
                {
                  "logical_date": "2026-12-24",
                  "by_category": {"work": 60, "development": 0, "physical": 30, "maintenance": 0, "personal": 0, "leisure": 45},
                  "productive_min": 90,
                  "personal_min": 0,
                  "leisure_min": 45,
                  "logged_min": 135
                },
                {
                  "logical_date": "2026-12-25",
                  "by_category": {"work": 60, "development": 45, "physical": 0, "maintenance": 15, "personal": 60, "leisure": 45},
                  "productive_min": 120,
                  "personal_min": 60,
                  "leisure_min": 45,
                  "logged_min": 225
                }
              ]
            }
        """.trimIndent()
        val stats = DayShiftJson.parseTimeStats(rawStats)
        assertEquals(2, stats.days.size)
        assertEquals("leisure", stats.activeTimer?.category)
        assertEquals(210, stats.totals.productiveMin)
        assertEquals(60, stats.totals.personalMin)
        assertEquals(90, stats.totals.leisureMin)
        assertEquals(360, stats.totals.loggedMin)
        assertEquals(120, stats.totals.minutesFor("work"))
        assertEquals(6, stats.categories.size)
        assertFalse(app.dayshift.data.TimeCategory.find(stats.categories, "personal")!!.isProductive)
        assertTrue(app.dayshift.data.TimeCategory.find(stats.categories, "work")!!.isProductive)
        assertEquals("0m", DayShiftJson.formatDurationOrZero(0))
        assertEquals("1h 30m", DayShiftJson.formatDurationOrZero(90))
    }

    @Test
    fun focusGroupingSeparatesPushFromCanDelay() {
        val behindCore = TaskItem(
            id = "a", title = "MEXT", isRecurring = true, importance = "core",
            evalMode = "weekly_volume",
            evaluation = app.dayshift.data.Evaluation(importance = "core", mode = "weekly_volume", status = "bad"),
        )
        val onTrackStd = TaskItem(
            id = "b", title = "Art", isRecurring = true, importance = "standard",
            evalMode = "weekly_volume",
            evaluation = app.dayshift.data.Evaluation(importance = "standard", mode = "weekly_volume", status = "good"),
        )
        val flex = TaskItem(
            id = "c", title = "Clean room", isRecurring = true, importance = "optional",
            evalMode = "flexible",
        )
        val done = TaskItem(id = "d", title = "Skin care", isRecurring = true, completed = true)
        val groups = app.dayshift.data.groupTasksByFocus(listOf(done, flex, onTrackStd, behindCore))
        assertEquals(listOf("MEXT"), groups.first { it.tier == app.dayshift.data.FocusTier.PUSH }.tasks.map { it.title })
        assertEquals(listOf("Art"), groups.first { it.tier == app.dayshift.data.FocusTier.TODAY }.tasks.map { it.title })
        assertEquals(listOf("Clean room"), groups.first { it.tier == app.dayshift.data.FocusTier.DELAY }.tasks.map { it.title })
        assertEquals(listOf("Skin care"), groups.first { it.tier == app.dayshift.data.FocusTier.DONE }.tasks.map { it.title })
    }

    @Test
    fun pendingOutboxRoundTripsCoalescesAndOverlaysStaleSnapshot() {
        val a1 = app.dayshift.data.PendingAction(
            kind = app.dayshift.data.PendingAction.KIND_TOGGLE_TASK,
            logicalDate = "2026-12-24",
            targetId = "skin",
            boolVal = true,
        )
        val a2 = app.dayshift.data.PendingAction(
            kind = app.dayshift.data.PendingAction.KIND_TOGGLE_TASK,
            logicalDate = "2026-12-24",
            targetId = "skin",
            boolVal = false,
        )
        val a3 = app.dayshift.data.PendingAction(
            kind = app.dayshift.data.PendingAction.KIND_TOGGLE_TASK,
            logicalDate = "2026-12-24",
            targetId = "skin",
            boolVal = true,
        )
        val c1 = app.dayshift.data.PendingAction(
            kind = app.dayshift.data.PendingAction.KIND_ADD_COUNTER,
            logicalDate = "2026-12-24",
            targetId = "water",
            intVal = 250,
            label = "Quick +250",
        )
        val c2 = app.dayshift.data.PendingAction(
            kind = app.dayshift.data.PendingAction.KIND_ADD_COUNTER,
            logicalDate = "2026-12-24",
            targetId = "water",
            intVal = 250,
            label = "Quick +250",
        )
        var q = emptyList<app.dayshift.data.PendingAction>()
        q = app.dayshift.data.PendingOutboxLogic.enqueue(q, a1)
        q = app.dayshift.data.PendingOutboxLogic.enqueue(q, a2)
        q = app.dayshift.data.PendingOutboxLogic.enqueue(q, a3)
        q = app.dayshift.data.PendingOutboxLogic.enqueue(q, c1)
        q = app.dayshift.data.PendingOutboxLogic.enqueue(q, c2)

        // Task toggle coalesced to 1 latest action, while both counter quick-adds were preserved
        assertEquals(3, q.size)
        val roundTripped = app.dayshift.data.PendingOutboxLogic.parse(app.dayshift.data.PendingOutboxLogic.serialize(q))
        assertEquals(3, roundTripped.size)
        assertTrue(roundTripped[0].boolVal)

        // Applying queued actions onto a stale server snapshot keeps skin care checked and water +500
        val stale = DaySnapshot(
            logicalDate = "2026-12-24",
            currentLogicalDate = "2026-12-24",
            isToday = true,
            isLateNight = false,
            nextResetAt = "",
            settings = AppSettings(),
            counters = listOf(CounterItem("water", "Water", "ml", 2000, "min", total = 1000, remaining = 1000)),
            tasks = listOf(TaskItem("skin", "Skin care", isRecurring = true, completed = false, defaultDurationMin = 10)),
        )
        val overlaid = app.dayshift.data.PendingOutboxLogic.applyToSnapshot(stale, roundTripped)
        assertTrue(overlaid.tasks.first().completed)
        assertEquals(10, overlaid.tasks.first().durationMin)
        assertEquals(1500, overlaid.counters.first().total)
        assertEquals(500, overlaid.counters.first().remaining)

        // Actions for another day don't leak into a different day's snapshot
        val otherDay = stale.copy(logicalDate = "2026-12-25")
        val overlaidOther = app.dayshift.data.PendingOutboxLogic.applyToSnapshot(otherDay, roundTripped)
        assertFalse(overlaidOther.tasks.first().completed)
        assertEquals(1000, overlaidOther.counters.first().total)
    }

    @Test
    fun parsesWeeklyScorecardAndEvaluations() {
        val raw = """
            {
              "logical_date": "2026-12-25",
              "overall_score": 82,
              "core_score": 90,
              "standard_score": 70,
              "counts": {"good": 2, "warn": 1, "bad": 0, "flexible": 1},
              "items": [
                {
                  "kind": "counter",
                  "id": "calories",
                  "name": "Calories",
                  "unit": "kcal",
                  "importance": "core",
                  "mode": "weekly_budget",
                  "status": "good",
                  "score": 100,
                  "label": "7d avg: 1.6k/1.5k",
                  "detail": "Avg 1571/1500 kcal across 7 logged days",
                  "actual_7d": 1571,
                  "target_7d": 1500
                }
              ]
            }
        """.trimIndent()
        val sc = DayShiftJson.parseScorecard(raw)
        assertEquals(82, sc.overallScore)
        assertEquals(90, sc.coreScore)
        assertEquals(2, sc.goodCount)
        assertEquals(1, sc.items.size)
        assertEquals("7d avg: 1.6k/1.5k", sc.items[0].evaluation.label)
        assertEquals("good", sc.items[0].evaluation.status)
    }
}
