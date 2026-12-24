package io.github.nanomuse.multiagent

import com.openminis.app.multiagent.orchestration.TeamPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamPresetTest {
    @Test fun defaultTeamPresetContainsEveryHandleRequiredByTheProjectFlow() {
        assertEquals(
            listOf("captain", "researcher", "coder", "critic", "writer"),
            TeamPreset.roleDefinitions.map { it.first },
        )
        assertTrue(TeamPreset.roleDefinitions.last().second.contains("تفاصيله السابقة"))
    }
}
