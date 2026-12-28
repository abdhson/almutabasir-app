package com.openminis.app.data.repository

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BotRepositoryBindingTest {
    @Test
    fun `bot session binding pins the selected model entry`() {
        val binding = JSONObject(botEntryBinding("gemini-3-1-flash-lite"))
        assertEquals("entry", binding.getString("type"))
        assertEquals("gemini-3-1-flash-lite", binding.getString("entryId"))
        assertTrue(binding.has("entryId"))
    }
}
