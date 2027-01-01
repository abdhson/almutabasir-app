package app.phonedive

import org.junit.Assert.assertEquals
import org.junit.Test

class BusyRequestTest {
    @Test
    fun theWordsOfTheUserWinOverTheSetting() {
        assertEquals(BusyRequest(false, "make it blue"), BusyRequest.route("make it blue", queueByDefault = false))
        assertEquals(BusyRequest(true, "make it blue"), BusyRequest.route("make it blue", queueByDefault = true))
        assertEquals(BusyRequest(true, "open YouTube"), BusyRequest.route("After that, open YouTube", queueByDefault = false))
        assertEquals(BusyRequest(true, "open WhatsApp"), BusyRequest.route("and then open WhatsApp", queueByDefault = false))
        assertEquals(BusyRequest(true, "open YouTube"), BusyRequest.route("open YouTube when you're done", queueByDefault = false))
        assertEquals(BusyRequest(false, "No, I mean the second one"), BusyRequest.route("No, I mean the second one", queueByDefault = true))
        assertEquals(BusyRequest(true, "افتح يوتيوب"), BusyRequest.route("بعدين افتح يوتيوب", queueByDefault = false))
        assertEquals(BusyRequest(true, "افتح يوتيوب"), BusyRequest.route("افتح يوتيوب لما تخلص", queueByDefault = false))
        assertEquals(BusyRequest(false, "لا، التاني"), BusyRequest.route("لا، التاني", queueByDefault = true))
        assertEquals(BusyRequest(false, "then"), BusyRequest.route("then", queueByDefault = false))
        assertEquals(BusyRequest(true, "notes app"), BusyRequest.route("notes app", queueByDefault = true))
    }
}
