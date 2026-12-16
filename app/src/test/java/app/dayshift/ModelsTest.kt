package app.dayshift

import app.dayshift.data.DayShiftJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsTest {
    @Test
    fun roundTripsDaySnapshot() {
        val raw = """
            {
              "logical_date": "2026-12-16",
              "current_logical_date": "2026-12-16",
              "is_today": true,
              "is_late_night": true,
              "next_reset_at": "2026-12-17T06:00:00+02:00",
              "settings": {
                "day_start_hour": 6,
                "timezone": "Europe/Riga",
                "calorie_target": 2100,
                "quick_calories": [100, 250, 500]
              },
              "tasks": [
                {
                  "id": "t1",
                  "title": "Brush teeth",
                  "section": "before_sleep",
                  "is_recurring": true,
                  "notes": "",
                  "sort_order": 0,
                  "completed": false,
                  "streak": 3
                },
                {
                  "id": "t2",
                  "title": "Buy milk",
                  "section": "general",
                  "is_recurring": false,
                  "notes": "Oat milk",
                  "sort_order": 1,
                  "completed": true,
                  "streak": 0
                }
              ],
              "calories": {
                "logical_date": "2026-12-16",
                "total_kcal": 1450,
                "target_kcal": 2100,
                "remaining_kcal": 650,
                "entries": [
                  {
                    "id": "c1",
                    "logical_date": "2026-12-16",
                    "kcal": 350,
                    "label": "Late yogurt",
                    "logged_at": "2026-12-17T00:30:00Z"
                  }
                ]
              }
            }
        """.trimIndent()

        val parsed = DayShiftJson.parseDaySnapshot(raw)
        assertEquals("2026-12-16", parsed.logicalDate)
        assertTrue(parsed.isLateNight)
        assertEquals(6, parsed.settings.dayStartHour)
        assertEquals(1, parsed.beforeSleepTasks.size)
        assertEquals(1, parsed.generalTasks.size)
        assertEquals(1450, parsed.calories.totalKcal)

        val reparsed = DayShiftJson.parseDaySnapshot(DayShiftJson.toJson(parsed))
        assertEquals(parsed, reparsed)
    }
}
