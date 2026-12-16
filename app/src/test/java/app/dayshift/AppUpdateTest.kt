package app.dayshift

import app.dayshift.update.AppUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test
    fun compareSemver() {
        assertTrue(AppUpdate.compare("1.0.1", "1.0.0") > 0)
        assertTrue(AppUpdate.compare("1.10.0", "1.2.9") > 0)
        assertEquals(0, AppUpdate.compare("1.0.0", "1.0.0"))
        assertTrue(AppUpdate.compare("0.9.9", "1.0.0") < 0)
    }

    @Test
    fun parsesNewerReleaseFromWebRedirect() {
        val rel = AppUpdate.newerFromRedirect(
            "1.0.0",
            "https://github.com/Sod3n/dayshift/releases/tag/v1.0.2",
        )
        assertNotNull(rel)
        assertEquals("1.0.2", rel!!.version)
        assertEquals(
            "https://github.com/Sod3n/dayshift/releases/download/v1.0.2/DayShift-1.0.2.apk",
            rel.apk,
        )
        assertNull(AppUpdate.newerFromRedirect("1.0.2", "https://github.com/Sod3n/dayshift/releases/tag/v1.0.2"))
        assertNull(AppUpdate.newerFromRedirect("1.0.3", "https://github.com/Sod3n/dayshift/releases/tag/v1.0.2"))
    }

    @Test
    fun parsesNewerReleaseApk() {
        val json = """
            {
              "tag_name": "v1.0.1",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/Sod3n/dayshift/releases/tag/v1.0.1",
              "body": "Bug fixes",
              "assets": [
                {
                  "name": "DayShift-1.0.1.apk",
                  "browser_download_url": "https://example.com/DayShift-1.0.1.apk",
                  "size": 4200000
                }
              ]
            }
        """.trimIndent()

        val rel = AppUpdate.newer("1.0.0", json)
        assertNotNull(rel)
        assertEquals("1.0.1", rel!!.version)
        assertEquals("https://example.com/DayShift-1.0.1.apk", rel.apk)
        assertEquals(4200000L, rel.size)

        assertNull(AppUpdate.newer("1.0.1", json))
        assertNull(AppUpdate.newer("1.2.0", json))
    }
}
