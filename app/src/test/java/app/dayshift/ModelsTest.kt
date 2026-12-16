package app.dayshift

import app.dayshift.data.DayShiftJson
import org.junit.Assert.assertEquals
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
                  "streak": 3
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
              ]
            }
        """.trimIndent()

        val parsed = DayShiftJson.parseDaySnapshot(raw)
        assertEquals("2026-12-16", parsed.logicalDate)
        assertTrue(parsed.isLateNight)
        assertEquals(6, parsed.settings.dayStartHour)
        assertEquals(2, parsed.counters.size)
        assertEquals("650 left", parsed.counters[0].statusLabel())
        assertEquals("1000 to go", parsed.counters[1].statusLabel())
        assertEquals(1, parsed.beforeSleepTasks.size)
        assertEquals(listOf(1, 3, 5), parsed.generalTasks[0].repeatDays)

        val reparsed = DayShiftJson.parseDaySnapshot(DayShiftJson.toJson(parsed))
        assertEquals(parsed, reparsed)
    }
}
