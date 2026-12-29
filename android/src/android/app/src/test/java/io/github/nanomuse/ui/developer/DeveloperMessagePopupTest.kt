package io.github.nanomuse.ui.developer

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeveloperMessagePopupTest {

    @Test
    fun `backup notice waits for setup completion home resume and stable screen`() {
        assertTrue(
            shouldShowBackupNotice(
                isHome = true,
                isResumed = true,
                isStable = true,
                isPending = true,
                wasShown = false,
            ),
        )
        assertFalse(eligible(isHome = false))
        assertFalse(eligible(isResumed = false))
        assertFalse(eligible(isStable = false))
        assertFalse(eligible(isPending = false))
        assertFalse(eligible(wasShown = true))
    }

    @Test
    fun `every base and language values directory contains all developer popup strings`() {
        val resourceRoot = locateResourceRoot()
        val valuesDirectories = Files.list(resourceRoot).use { paths ->
            paths.iterator().asSequence()
                .filter { Files.isDirectory(it) && it.fileName.toString().startsWith("values") }
                .filter { it.fileName.toString() != "values-night" }
                .toList()
        }
        assertTrue("No values* directories found under $resourceRoot", valuesDirectories.isNotEmpty())

        for (directory in valuesDirectories) {
            val names = mutableSetOf<String>()
            Files.walk(directory).use { paths ->
                paths.iterator().asSequence()
                    .filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".xml") }
                    .forEach { xml ->
                        val document = DocumentBuilderFactory.newInstance()
                            .newDocumentBuilder()
                            .parse(xml.toFile())
                        val strings = document.getElementsByTagName("string")
                        for (index in 0 until strings.length) {
                            strings.item(index).attributes?.getNamedItem("name")?.nodeValue?.let(names::add)
                        }
                    }
            }
            val missing = REQUIRED_KEYS - names
            assertTrue("$directory is missing developer popup strings: $missing", missing.isEmpty())
        }
    }

    private fun eligible(
        isHome: Boolean = true,
        isResumed: Boolean = true,
        isStable: Boolean = true,
        isPending: Boolean = true,
        wasShown: Boolean = false,
    ) = shouldShowBackupNotice(isHome, isResumed, isStable, isPending, wasShown)

    private fun locateResourceRoot(): Path {
        val workingDirectory = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize()
        val candidates = mutableListOf<Path>()
        var current: Path? = workingDirectory
        repeat(8) {
            val directory = current ?: return@repeat
            candidates.add(directory.resolve("src/main/res"))
            candidates.add(directory.resolve("android/src/android/app/src/main/res"))
            current = directory.parent
        }
        return candidates.firstOrNull { Files.isDirectory(it) }
            ?: error("Could not locate app/src/main/res from $workingDirectory")
    }

    private companion object {
        val REQUIRED_KEYS = setOf(
            "nm_dev_popup_name",
            "nm_dev_email_spam",
            "nm_dev_backup_notice",
            "nm_dev_restore_backup",
            "nm_dev_popup_close",
        )
    }
}
