package io.github.nanomuse.i18n

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HardcodedArabicSettingsTest {
    private val sourceRoot = File("src/main/java")
    private val arabic = Regex("[\\u0600-\\u06FF]")

    @Test
    fun `visible settings and cloud UI do not hardcode Arabic copy`() {
        val roots = listOf(
            File(sourceRoot, "com/openminis/app/ui/settings"),
            File(sourceRoot, "com/openminis/app/ui/navigation/AppNavigation.kt"),
            File(sourceRoot, "io/github/nanomuse/ui/cloud"),
            File(sourceRoot, "io/github/nanomuse/ui/developer/DeveloperMessageBubblePopup.kt"),
        )
        val files = roots.flatMap { root ->
            if (root.isDirectory) root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
            else listOf(root).filter { it.isFile }
        }
        assertTrue("expected settings/cloud UI sources to be scanned", files.isNotEmpty())

        val offenders = files.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                if (!arabic.containsMatchIn(line) || '"' !in line || allowedSearchOrSelfName(file, line)) null
                else "${file.path}:${index + 1}: ${line.trim()}"
            }
        }
        assertTrue("Arabic UI copy must come from localized resources:\n${offenders.joinToString("\n")}", offenders.isEmpty())
    }

    private fun allowedSearchOrSelfName(file: File, line: String): Boolean =
        file.name == "SettingsSearchIndex.kt" ||
            (file.name == "SettingsScreen.kt" && "backup restore export import" in line) ||
            (file.name == "AppearanceScreen.kt" && "LanguageOption(" in line) ||
            "عبدالسميع" in line || "@abdlsamea" in line
}
