package app.phonedive

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class JoyrideCoreTest {
    @Test fun editorSecurityCatchesMaskedPasswordsAndVisiblePasswordOnlyWithPasswordCue() {
        val visiblePass = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        // Masked password inputs are always sensitive, even with no label/hint.
        assertTrue(EditorSecurity.isSensitiveInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertTrue(EditorSecurity.isSensitiveInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD))
        assertTrue(EditorSecurity.isSensitiveInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        // Visible-password (0x91) is widely used by non-password fields (like hex color pickers) to disable autocorrect.
        assertFalse(EditorSecurity.isSensitiveInputType(visiblePass))
        assertFalse(EditorSecurity.isSensitiveInputType(visiblePass, "Hex", "com.adsk.sketchbook:id/hex_input"))
        assertFalse(EditorSecurity.isSensitiveInputType(visiblePass or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, "#CE1126"))
        // Visible-password with real password cues (e.g. "Show password" toggled on) stays protected.
        assertTrue(EditorSecurity.isSensitiveInputType(visiblePass, "Password"))
        assertTrue(EditorSecurity.isSensitiveInputType(visiblePass, "com.example:id/etPassword"))
        assertTrue(EditorSecurity.isSensitiveInputType(visiblePass, "Enter passcode"))
        assertTrue(EditorSecurity.isSensitiveInputType(visiblePass, "كلمة المرور"))
        assertTrue(EditorSecurity.isSensitiveInputType(visiblePass, "PIN code"))
        // Regular non-password inputs are never sensitive.
        assertFalse(EditorSecurity.isSensitiveInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL))
        assertFalse(EditorSecurity.isSensitiveInputType(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS))
    }

    @Test fun safeNavigationNeverTriggersSendOrGo() {
        assertEquals(EditorInfo.IME_ACTION_NEXT, EditorSecurity.safeNavigationAction("tab", EditorInfo.IME_ACTION_NEXT))
        assertEquals(EditorInfo.IME_ACTION_NEXT, EditorSecurity.safeNavigationAction("tab", EditorInfo.IME_FLAG_NAVIGATE_NEXT))
        assertNull(EditorSecurity.safeNavigationAction("tab", EditorInfo.IME_ACTION_SEND))
        assertNull(EditorSecurity.safeNavigationAction("tab", EditorInfo.IME_ACTION_GO))
        assertNull(EditorSecurity.safeNavigationAction("enter", EditorInfo.IME_ACTION_SEND))
        assertEquals(EditorInfo.IME_ACTION_NEXT, EditorSecurity.safeNavigationAction("enter", EditorInfo.IME_ACTION_NEXT))
    }

    @Test fun spliceTextInsertsAtSelectionWithoutWipingField() {
        assertEquals("Hello world!" to 11, EditorSecurity.spliceText("Hello!", 5, 5, " world"))
        assertEquals("Hi there" to 8, EditorSecurity.spliceText("Hi world", 3, 8, "there"))
        assertNull(EditorSecurity.spliceText("abc", -1, 2, "x"))
        assertNull(EditorSecurity.spliceText("abc", 0, 9, "x"))
    }

    @Test fun editorBindingSupportsNumericPhoneDateAndRejectsPasswords() {
        val b = EditorBinding(windowId = 42, packageName = "com.example.app", inputType = InputType.TYPE_CLASS_TEXT)
        assertTrue(b.matches(42, "com.example.app", InputType.TYPE_CLASS_TEXT))
        assertTrue(b.matches(42, "com.example.app", InputType.TYPE_CLASS_NUMBER))
        assertTrue(b.matches(42, "com.example.app", InputType.TYPE_CLASS_PHONE))
        assertTrue(b.matches(42, "com.example.app", InputType.TYPE_CLASS_DATETIME))
        assertFalse(b.matches(99, "com.example.app", InputType.TYPE_CLASS_TEXT))
        assertFalse(b.matches(42, "com.other.app", InputType.TYPE_CLASS_TEXT))
        assertFalse(b.matches(42, "com.example.app", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertFalse(b.matches(42, "com.example.app", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD))
        val visiblePass = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        assertTrue(b.matches(42, "com.example.app", visiblePass, "Hex color"))
        assertFalse(b.matches(42, "com.example.app", visiblePass, "Password"))
    }

    @Test fun sessionMicrophoneHonorsPreConnectMute() {
        val calls = mutableListOf<Boolean>()
        val mic = SessionMicrophone(applyRecording = { enabled, done -> calls += enabled; done() })
        mic.setMuted(true)
        assertTrue(calls.isEmpty())
        mic.connect()
        assertTrue(calls.isEmpty()) // stayed muted through startup
        mic.setMuted(false)
        assertEquals(listOf(true), calls)
        mic.setMuted(true)
        assertEquals(listOf(true, false), calls)
    }

    @Test fun accessGuideDetectsSamsungSdkVersions() {
        assertFalse(AccessGuide.select("Google", "google", 35).isSamsung)
        assertEquals(AccessGuide.GALAXY_14, AccessGuide.select("samsung", "samsung", 34))
        assertEquals(AccessGuide.GALAXY_15, AccessGuide.select("Samsung", "samsung", 35))
        assertEquals(AccessGuide.GALAXY_16, AccessGuide.select("SAMSUNG", "samsung", 36))
    }

    @Test fun websiteInstallNeedsTheRestrictedGuide() {
        assertTrue(RestrictedSettings.blockedSource(android.content.pm.PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE))
        assertTrue(RestrictedSettings.blockedSource(android.content.pm.PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE))
        assertFalse(RestrictedSettings.blockedSource(android.content.pm.PackageInstaller.PACKAGE_SOURCE_STORE))
        assertFalse(RestrictedSettings.blockedSource(android.content.pm.PackageInstaller.PACKAGE_SOURCE_UNSPECIFIED))
    }

    @Test fun stimeFramesInjectsSeiBeforeH264SliceAndCaptureSizeIsEven() {
        val (pw, ph) = StimeVideoEncoderFactory.captureSize(1080, 2400)
        assertEquals(540, pw)
        assertEquals(0, ph % 2)
        val (lw, lh) = StimeVideoEncoderFactory.captureSize(2400, 1080)
        assertEquals(540, lh)
        assertEquals(0, lw % 2)

        // Minimal Annex-B IDR slice (00 00 00 01 65 88 84)
        val raw = ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1, 0x65, 0x88.toByte(), 0x84.toByte()))
        val out = StimeFrames.timedSample(raw, ntpMs = 3_975_000_000_123L, elapsedUs = 50_000L)
        val bytes = ByteArray(out.remaining()).also { out.get(it) }
        // Starts with Annex-B SEI NAL (00 00 00 01 06) and preserves the original IDR slice at the end
        assertEquals(0, bytes[0].toInt())
        assertEquals(0, bytes[1].toInt())
        assertEquals(0, bytes[2].toInt())
        assertEquals(1, bytes[3].toInt())
        assertEquals(6, bytes[4].toInt())
        assertEquals(0x84.toByte(), bytes.last())

        // Standalone SPS/PPS config packet (NAL 7 & 8, no slice 1..5) must return null so encoder forwards untouched.
        val spsPps = ByteBuffer.wrap(byteArrayOf(0, 0, 0, 1, 0x67, 0x42, 0x00, 0x1E, 0, 0, 0, 1, 0x68, 0xCE.toByte()))
        assertNull(StimeFrames.timedSampleOrNull(spsPps, ntpMs = 3_975_000_000_123L, elapsedUs = 50_000L))
    }

    @Test fun pictureClockAdvancesMonotonicallyWithinSameMillisecond() {
        var fakeNs = 1_000_000L
        val clock = PictureClock(
            nowNanos = { fakeNs },
            waitNanos = { fakeNs += it },
            originNtpMs = 1_000_000L,
        )
        val (t1, _) = clock.next()
        val (t2, _) = clock.next()
        assertTrue(t2 > t1)
    }
}
