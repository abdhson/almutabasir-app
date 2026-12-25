package io.github.nanomuse.hands

import org.junit.Assert.*
import org.junit.Test

class HandsInstantRouterTest {
    private val router = HandsInstantRouter()
    private val apps = listOf(
        HandsApps.App("واتساب", "com.whatsapp"),
        HandsApps.App("واتساب أعمال", "com.whatsapp.w4b"),
        HandsApps.App("Telegram", "org.telegram.messenger"),
        HandsApps.App("YouTube", "com.google.android.youtube"),
        HandsApps.App("Notes", "com.miui.notes"),
    )

    @Test fun acceptsSingleCommandsInArabicAndEnglish() {
        assertTrue(router.route("لو سمحت انزل", "s", "com.example", apps)!!.action is HandsAction.Scroll)
        assertTrue(router.route("انزل.", "s", "com.example", apps)!!.action is HandsAction.Scroll)
        assertTrue(router.route("go back", "s", "com.example", apps)!!.action is HandsAction.Back)
        assertTrue(router.route("افتح واتساب", "s", "com.example", apps)!!.action is HandsAction.OpenApp)
        assertEquals("wifi", (router.route("wifi settings", "s", "com.example", apps)!!.action as HandsAction.OpenSettings).target)
        assertEquals("wifi", (router.route("افتح الواي فاي", "s", "com.example", apps)!!.action as HandsAction.OpenSettings).target)
    }

    @Test fun rejectsCompoundAndAmbiguousCommands() {
        assertNull(router.route("افتح واتساب وابعت لأحمد مرحبا", "s", "com.example", apps))
        assertNull(router.route("scroll down and click buy", "s", "com.example", apps))
        assertNull(router.route("افتح وات", "s", "com.example", apps))
    }

    @Test fun routesArabicAppAliasesInstantly() {
        assertEquals("Telegram", (router.route("افتح التليجرام", "s", "com.example", apps)!!.action as HandsAction.OpenApp).appName)
        assertEquals("Telegram", (router.route("افتح ألتجرام", "s", "com.example", apps)!!.action as HandsAction.OpenApp).appName)
        assertEquals("Telegram", (router.route("افتح التلقرام", "s", "com.example", apps)!!.action as HandsAction.OpenApp).appName)
        assertEquals("YouTube", (router.route("افتح اليوتيوب", "s", "com.example", apps)!!.action as HandsAction.OpenApp).appName)
        assertEquals("Notes", (router.route("افتح الملاحظات", "s", "com.example", apps)!!.action as HandsAction.OpenApp).appName)
    }

    @Test fun routesExitAndMainMenuCommandsHomeInstantly() {
        assertEquals(HandsAction.Home, router.route("اخرج", "s", "com.example", apps)!!.action)
        assertEquals(HandsAction.Home, router.route("اطلع", "s", "com.example", apps)!!.action)
        assertEquals(HandsAction.Home, router.route("ارجع للقائمة الرئيسية", "s", "com.example", apps)!!.action)
        assertEquals(HandsAction.Home, router.route("روح للرئيسية", "s", "com.example", apps)!!.action)
    }

    @Test fun prefersPrimaryPackageWhenAliasMatchesMultipleApps() {
        val action = router.route("افتح واتساب", "s", "com.example", apps)!!.action as HandsAction.OpenApp
        assertEquals("واتساب", action.appName)
    }

    @Test fun routesCloseAndCorrectionCommandsHomeInstantly() {
        assertEquals(HandsAction.Home, router.route("سكر اليوتيوب", "s", "com.google.android.youtube", apps)!!.action)
        assertEquals(HandsAction.Home, router.route("افتح سكر اليوتيوب اغلق اليوتيوب", "s", "com.google.android.youtube", apps)!!.action)
    }

    @Test fun continuationRequiresSameSessionAndAppWithin15Seconds() {
        val first = router.route("انزل", "s", "com.example", apps)!!
        val key = first.scrollKey!!
        router.rememberScroll(key, 1000L)
        assertNotNull(router.routeContinuation("كمان", key, "s", "com.example", 15_999L))
        assertNull(router.routeContinuation("كمان", key, "other", "com.example", 15_999L))
        assertNull(router.routeContinuation("كمان", key, "s", "com.example", 16_001L))
    }

    @Test fun nonScrollCommandsDoNotRenewLastScroll() {
        val first = router.route("انزل", "s", "com.example", apps)!!
        val key = first.scrollKey!!
        router.rememberScroll(key, 1000L)
        router.route("back", "s", "com.example", apps)
        assertNull(router.routeContinuation("كمان", key, "s", "com.example", 16_001L))
    }
}
