package com.openminis.app.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UITreeSerializerTest {
    private fun candidate(
        pkg: String = "com.example.app",
        path: List<Int> = listOf(0),
        text: String? = "Send",
        password: Boolean = false,
        clickable: Boolean = true,
        left: Int = 10,
        top: Int = 20,
        right: Int = 110,
        bottom: Int = 80,
    ) = UiTreeCandidate(
        packageName = pkg,
        windowId = 1,
        path = path,
        className = "android.widget.Button",
        text = text,
        visible = true,
        clickable = clickable,
        password = password,
        left = left,
        top = top,
        right = right,
        bottom = bottom,
    )

    @Test fun assignsShortIdsAndMarksInteractiveItems() {
        val snapshot = UITreeSerializer.serialize("com.example.app", 1080, 2400, listOf(candidate()))
        assertEquals("1", snapshot.items.single().id)
        assertEquals("btn", snapshot.items.single().type)
        assertEquals("c", snapshot.items.single().actions)
        assertTrue(snapshot.items.single().marked)
        assertEquals(snapshot.items.single().ref, snapshot.refsById["1"])
        assertEquals(snapshot.snapshotId, snapshot.toJson().getString("snapshotId"))
    }

    @Test fun excludesOwnPackageHiddenZeroSizeAndOffscreenItems() {
        val candidates = listOf(
            candidate(pkg = UITreeSerializer.OWN_PACKAGE, path = listOf(0)),
            candidate(path = listOf(1), left = 5, top = 5, right = 5, bottom = 30),
            candidate(path = listOf(2), left = 1200, top = 20, right = 1300, bottom = 80),
            candidate(path = listOf(3), clickable = false, text = null).copy(contentDescription = null, viewId = null),
            candidate(path = listOf(4), clickable = true, text = "visible"),
        )
        val snapshot = UITreeSerializer.serialize("com.example.app", 1080, 2400, candidates)
        assertEquals(1, snapshot.items.size)
        assertEquals("visible", snapshot.items.single().label)
    }

    @Test fun masksPasswordWithoutSerializingAnySuppliedSecret() {
        val snapshot = UITreeSerializer.serialize(
            "com.example.app", 1080, 2400,
            listOf(candidate(text = "very-secret-password", password = true).copy(contentDescription = "hidden secret hint", editable = true)),
        )
        val json = snapshot.toJson().toString()
        assertEquals("[حقل كلمة مرور]", snapshot.items.single().label)
        assertFalse(snapshot.items.single().actions.contains('e'))
        assertFalse(json.contains("very-secret-password"))
        assertFalse(json.contains("hidden secret hint"))
    }

    @Test fun capsTreeAtSeventyTwoAndMarksAtThirtyTwo() {
        val nodes = (0 until 90).map { candidate(path = listOf(it), text = "button $it") }
        val snapshot = UITreeSerializer.serialize("com.example.app", 1080, 2400, nodes)
        assertEquals(UITreeSerializer.MAX_NODES, snapshot.items.size)
        assertEquals(UITreeSerializer.MAX_MARKS, snapshot.markedItems.size)
    }

    @Test fun clipsBoundsToRealDisplayAndChangesSnapshotIdWithTree() {
        val clipped = candidate(left = -10, top = -5, right = 2000, bottom = 3000)
        val first = UITreeSerializer.serialize("com.example.app", 1080, 2400, listOf(clipped))
        assertEquals(listOf(0, 0, 1080, 2400), first.items.single().bounds)
        val same = UITreeSerializer.serialize("com.example.app", 1080, 2400, listOf(clipped))
        val changed = UITreeSerializer.serialize("com.example.app", 1080, 2400, listOf(clipped.copy(text = "Different")))
        assertEquals(first.snapshotId, same.snapshotId)
        assertNotEquals(first.snapshotId, changed.snapshotId)
    }

    @Test fun snapshotsAreBoundToForegroundPackage() {
        val first = UITreeSerializer.serialize("com.example.app", 1080, 2400, listOf(candidate()))
        val other = UITreeSerializer.serialize("com.other.app", 1080, 2400, listOf(candidate(pkg = "com.other.app")))
        assertNotEquals(first.snapshotId, other.snapshotId)
        assertEquals("com.other.app", other.packageName)
    }
}
