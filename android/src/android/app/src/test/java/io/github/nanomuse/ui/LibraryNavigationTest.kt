package io.github.nanomuse.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LibraryNavigationTest {
    private fun source(path: String): String = File(path).readText()

    @Test
    fun bottomBarKeepsOnlyChatLibraryAndSettings() {
        val bar = source("src/main/java/io/github/nanomuse/ui/home/MuseBottomBar.kt")
        assertTrue(bar.contains("listOf(HomeTab.CHAT, HomeTab.LIBRARY, HomeTab.SETTINGS)"))
    }

    @Test
    fun libraryExposesExistingIdeasFeedAndGoalsRoutes() {
        val library = source("src/main/java/io/github/nanomuse/ui/library/LibraryTab.kt")
        val home = source("src/main/java/io/github/nanomuse/ui/home/NanoMuseHome.kt")
        assertTrue(library.contains("HomeTab.IDEAS"))
        assertTrue(library.contains("HomeTab.FEED"))
        assertTrue(library.contains("HomeTab.GOALS"))
        assertTrue(home.contains("onOpenTab = { tab = it }"))
        assertTrue(home.contains("onBack = { tab = HomeTab.LIBRARY }"))
    }

    @Test
    fun arabicLibraryCopyIsPresent() {
        val arabic = source("src/main/res/values-ar/strings.xml")
        assertTrue(arabic.contains("name=\"nm_library_quick_access_title\""))
        assertTrue(arabic.contains("name=\"nm_ideas_intro\""))
        assertTrue(arabic.contains("name=\"nm_feed_quick_intro\""))
        assertTrue(arabic.contains("name=\"nm_goals_intro\""))
    }
}
