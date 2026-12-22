package com.openminis.app.multiagent

import com.openminis.app.multiagent.orchestration.TeamToolPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamHardeningTest {
    @Test
    fun `tool policy never expands a bot allow list`() {
        val policy = TeamToolPolicy(setOf("delete_file"), approvalRequired = true)
        assertTrue(policy.allows("read_file", setOf("read_file")))
        assertFalse(policy.allows("delete_file", setOf("read_file")))
        assertTrue(policy.requiresApproval("delete_file"))
        assertFalse(policy.requiresApproval("read_file"))
    }
}
