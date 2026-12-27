package com.openminis.app.sandbox

import android.content.Context
import com.openminis.app.sandbox.offload.resolveBrowserCookiesFileForSession
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.mockito.Mockito

class BrowserCookiesSessionPathTest {
    @Test
    fun `cookies files resolve into isolated session browser directories`() {
        val filesDir = Files.createTempDirectory("browser-cookie-sessions").toFile()
        try {
            val context = Mockito.mock(Context::class.java)
            Mockito.`when`(context.filesDir).thenReturn(filesDir)

            val first = resolveBrowserCookiesFileForSession(
                "/var/minis/browser/cookies.txt", "session-one", context,
            )
            val second = resolveBrowserCookiesFileForSession(
                "/var/minis/browser/cookies.txt", "session-two", context,
            )

            assertNotNull(first)
            assertNotNull(second)
            assertNotEquals(first!!.canonicalPath, second!!.canonicalPath)
            first.parentFile!!.mkdirs()
            second.parentFile!!.mkdirs()
            first.writeText("cookie=one")
            second.writeText("cookie=two")
            assertEquals("cookie=one", first.readText())
            assertEquals("cookie=two", second.readText())
        } finally {
            filesDir.deleteRecursively()
        }
    }
}
