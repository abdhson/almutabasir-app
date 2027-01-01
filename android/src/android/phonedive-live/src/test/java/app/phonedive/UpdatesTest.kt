package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    @Test fun readsTheVersionFromTheRedirect() {
        assertEquals("1.0.5", Updates.versionIn("https://github.com/tamtom/phonedive/releases/tag/v1.0.5"))
        assertNull(Updates.versionIn("https://github.com/login"))
        assertNull(Updates.versionIn(null))
    }

    @Test fun onlyAHigherVersionIsAnUpdate() {
        assertTrue(Updates.isNewer("1.0.10", "1.0.9"))
        assertTrue(Updates.isNewer("1.1", "1.0.9"))
        assertFalse(Updates.isNewer("1.0.5", "1.0.5"))
        assertFalse(Updates.isNewer("1.0.4", "1.0.5"))
        assertFalse(Updates.isNewer(null, "1.0.5"))
    }
}
