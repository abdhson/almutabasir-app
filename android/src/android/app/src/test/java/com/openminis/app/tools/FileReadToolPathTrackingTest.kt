package com.openminis.app.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileReadToolPathTrackingTest {
    @Test
    fun `skill tracking path unwraps value wrapper and matches execution path`() {
        val args = """{"path":"<value#abc123>\n/var/minis/skills/example/SKILL.md</value#abc123>"}"""

        assertEquals(
            "/var/minis/skills/example/SKILL.md",
            FileReadTool.pathForSkillTracking(args),
        )
    }

    @Test
    fun `mismatched wrapped path is not recorded as skill usage`() {
        val args = """{"path":"<value#abc123>\n/var/minis/skills/example/SKILL.md</value#def456>"}"""

        assertNull(FileReadTool.pathForSkillTracking(args))
    }
}
