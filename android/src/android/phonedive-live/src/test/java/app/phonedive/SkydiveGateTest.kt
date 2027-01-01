package app.phonedive

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkydiveGateTest {
    private val own = "app.phonedive"

    @Test
    fun opensAnotherAppFromPhoneDive() {
        assertNull(SkydiveGate.target(own, own, leaves = true))
        assertNull(SkydiveGate.target(null, own, leaves = true))
        assertNull(SkydiveGate.target("com.android.systemui", own, leaves = true))
    }

    @Test
    fun neverTapsPhoneDiveOrTheSystem() {
        assertEquals("PhoneDive itself is in front", SkydiveGate.target(own, own, leaves = false))
        assertNotNull(SkydiveGate.target("com.android.systemui", own, leaves = false))
        assertNotNull(SkydiveGate.target(null, own, leaves = false))
        assertNull(SkydiveGate.target("com.canva.editor", own, leaves = false))
    }

    @Test
    fun actsOnlyOnTheScreenThatTheModelSaw() {
        fun timing(
            checking: Boolean = false, same: Boolean = true, fence: Boolean = true, moved: Boolean = false,
            frame: Double = 0.1, command: Double = 0.1,
        ) = SkydiveGate.timing(checking, same, fence, moved, frame, command)
        assertNull(timing())
        assertNull(timing(frame = 2.9, command = 4.9))
        assertNotNull(timing(checking = true))
        assertNotNull(timing(same = false))
        assertNotNull(timing(fence = false))
        assertNotNull(timing(moved = true))
        assertNotNull(timing(frame = 3.0))
        assertNotNull(timing(command = 5.0))
    }

    @Test
    fun aDrawingKeepsGoingButAScrollStopsOldPlans() {
        fun late(byDrag: Boolean, type: String) = SkydiveGate.plannedBeforeMove(1.0, 2.0, byDrag, type)
        for (type in listOf("computer.move", "computer.drag", "computer.release")) {
            assertFalse(late(true, type))
            assertTrue(late(false, type))
        }
        assertTrue(late(true, "computer.click"))
        assertFalse(late(false, "computer.scroll"))
        assertFalse(SkydiveGate.plannedBeforeMove(3.0, 2.0, false, "computer.click"))
    }

    @Test
    fun keepsEveryPointOfADrawnLine() {
        fun cmd(name: String) = org.json.JSONObject().put("type", "computer.$name")
        fun at(name: String, x: Int, y: Int) = cmd(name).put("x", x).put("y", y)
        fun line(vararg points: Pair<Int, Int>): SkydiveGesture.Drag {
            val cursor = SkydiveCursor(1000, 1000)
            cursor.decode(at("move", 500, 700), 1.0)
            cursor.decode(cmd("drag").put("button", "left"), 1.0)
            points.forEach { cursor.decode(at("move", it.first, it.second), 1.0) }
            return (cursor.decode(cmd("release"), 1.1) as SkydiveCommand.Action).action.phoneGesture as SkydiveGesture.Drag
        }
        val straight = line(300 to 400)
        assertTrue(straight.via.isEmpty() && straight.valid)
        val curve = line(300 to 400, 400 to 300, 500 to 400)
        assertEquals(listOf(SkydivePoint(0.3, 0.4), SkydivePoint(0.4, 0.3)), curve.via)
        assertEquals(0.4, curve.y2, 0.0)
        val closed = line(300 to 400, 700 to 400, 500 to 700)
        assertTrue("a closed shape ends where it starts", closed.valid && closed.x1 == closed.x2 && closed.y1 == closed.y2)
    }

    private fun share(width: Int, height: Int, stride: Int, luma: (Int, Int) -> Int): Double {
        val y = ByteBuffer.allocateDirect(stride * height)
        for (r in 0 until height) for (c in 0 until stride) y.put(r * stride + c, (if (c < width) luma(c, r) else 255).toByte())
        return HiddenScreen.blackShare(y, stride, width, height)
    }

    @Test
    fun findsAHiddenAppBelowAndroidsMessage() {
        assertTrue(share(90, 140, 96) { _, r -> if (r in 100..107) 60 else 16 } >= HiddenScreen.BLACK_SHARE)
        assertFalse(share(90, 140, 96) { _, _ -> 235 } >= HiddenScreen.BLACK_SHARE)
        assertFalse("a dark app is not a hidden app", share(90, 140, 96) { _, _ -> 32 } >= HiddenScreen.BLACK_SHARE)
        assertEquals(0.0, HiddenScreen.blackShare(ByteBuffer.allocate(0), 0, 0, 0), 0.0)
    }

    @Test
    fun goesBackOnlyFromAPanelInTheSameApp() {
        assertTrue(HiddenScreen.shouldGoBack("a", "a", hasPassword = false))
        assertFalse(HiddenScreen.shouldGoBack("a", "a", hasPassword = true))
        assertFalse(HiddenScreen.shouldGoBack("a", "b", hasPassword = false))
        assertFalse(HiddenScreen.shouldGoBack(null, null, hasPassword = false))
    }
}
