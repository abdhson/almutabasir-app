package com.openminis.app.live

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.math.hypot

/** Safe, compact inputs collected from AccessibilityNodeInfo. Password values must be null at source. */
internal data class UiTreeCandidate(
    val packageName: String,
    val windowId: Int,
    val path: List<Int>,
    val className: String,
    val viewId: String? = null,
    val text: String? = null,
    val contentDescription: String? = null,
    val visible: Boolean = true,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val password: Boolean = false,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

internal data class UiNodeRef(
    val packageName: String,
    val windowId: Int,
    val path: List<Int>,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val password: Boolean,
)

internal data class UiTreeItem(
    val id: String,
    val type: String,
    val label: String,
    val actions: String,
    val bounds: List<Int>,
    val marked: Boolean,
    val ref: UiNodeRef,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("t", type)
        .put("label", label)
        .put("acts", actions)
        .put("b", JSONArray(bounds))
}

internal data class UiTreeSnapshot(
    val snapshotId: String,
    val packageName: String,
    val width: Int,
    val height: Int,
    val items: List<UiTreeItem>,
) {
    val refsById: Map<String, UiNodeRef> = items.associate { it.id to it.ref }
    val markedItems: List<UiTreeItem> = items.filter(UiTreeItem::marked).take(UITreeSerializer.MAX_MARKS)

    fun toJson(): JSONObject = JSONObject()
        .put("snapshotId", snapshotId)
        .put("packageName", packageName)
        .put("display", JSONArray().put(width).put(height))
        .put("nodes", JSONArray().apply { items.forEach { put(it.toJson()) } })
}

/** Deterministic serializer; it never reads Android nodes or retains AccessibilityNodeInfo instances. */
internal object UITreeSerializer {
    const val MAX_NODES = 72
    const val MAX_MARKS = 32
    const val MAX_LABEL_CHARS = 50
    const val OWN_PACKAGE = "io.github.almutabasir.app"

    fun serialize(
        foregroundPackage: String,
        width: Int,
        height: Int,
        candidates: List<UiTreeCandidate>,
        maxNodes: Int = MAX_NODES,
    ): UiTreeSnapshot {
        val safeWidth = width.coerceAtLeast(1)
        val safeHeight = height.coerceAtLeast(1)
        val limit = maxNodes.coerceIn(1, MAX_NODES)
        val usable = candidates.mapNotNull { candidate ->
            if (!candidate.visible || candidate.packageName == OWN_PACKAGE || candidate.packageName.isBlank()) return@mapNotNull null
            val left = candidate.left.coerceIn(0, safeWidth)
            val top = candidate.top.coerceIn(0, safeHeight)
            val right = candidate.right.coerceIn(0, safeWidth)
            val bottom = candidate.bottom.coerceIn(0, safeHeight)
            if (right <= left || bottom <= top) return@mapNotNull null
            if (!candidate.clickable && !candidate.editable && !candidate.scrollable &&
                candidate.text.isNullOrBlank() && candidate.contentDescription.isNullOrBlank() && candidate.viewId.isNullOrBlank() && !candidate.password
            ) return@mapNotNull null
            RankedCandidate(candidate, left, top, right, bottom)
        }
        val centerX = safeWidth / 2.0
        val centerY = safeHeight / 2.0
        fun isInteractive(node: UiTreeCandidate) = node.clickable || (node.editable && !node.password) || node.scrollable
        val selected = usable.sortedWith(
            compareByDescending<RankedCandidate> { isInteractive(it.candidate) }
                .thenBy { hypot((it.left + it.right) / 2.0 - centerX, (it.top + it.bottom) / 2.0 - centerY) }
                .thenBy { it.candidate.path.size },
        ).take(limit)
        val interactiveSelected = selected.filter { isInteractive(it.candidate) }
            .take(MAX_MARKS).map { it.candidate.windowId to it.candidate.path }.toSet()
        val items = selected.mapIndexed { index, ranked ->
            val node = ranked.candidate
            val interactive = isInteractive(node)
            val label = when {
                node.password -> "[حقل كلمة مرور]"
                else -> sanitizeLabel(node.text, node.contentDescription, node.viewId)
            }
            val actions = buildString {
                if (node.clickable) append('c')
                if (node.editable && !node.password) append('e')
                if (node.scrollable) append('s')
            }
            UiTreeItem(
                id = (index + 1).toString(),
                type = when {
                    node.editable -> "input"
                    node.scrollable -> "list"
                    node.clickable -> "btn"
                    else -> "txt"
                },
                label = label,
                actions = actions,
                bounds = listOf(ranked.left, ranked.top, ranked.right, ranked.bottom),
                marked = interactive && (node.windowId to node.path) in interactiveSelected,
                ref = UiNodeRef(
                    packageName = node.packageName,
                    windowId = node.windowId,
                    path = node.path.toList(),
                    left = ranked.left,
                    top = ranked.top,
                    right = ranked.right,
                    bottom = ranked.bottom,
                    password = node.password,
                ),
            )
        }
        val packageName = foregroundPackage.takeIf { it.isNotBlank() && it != OWN_PACKAGE }.orEmpty()
        val canonical = buildString {
            append(packageName).append('|').append(safeWidth).append('x').append(safeHeight)
            items.forEach { item -> append('|').append(item.id).append(':').append(item.type).append(':').append(item.label)
                .append(':').append(item.actions).append(':').append(item.bounds.joinToString(","))
                .append(':').append(item.ref.windowId).append(':').append(item.ref.path.joinToString(".")) }
        }
        val snapshotId = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(Charsets.UTF_8))
            .take(8).joinToString("") { "%02x".format(it) }
        return UiTreeSnapshot(snapshotId, packageName, safeWidth, safeHeight, items)
    }

    private data class RankedCandidate(
        val candidate: UiTreeCandidate,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    private fun sanitizeLabel(text: String?, description: String?, viewId: String?): String {
        val source = text?.takeIf(String::isNotBlank)
            ?: description?.takeIf(String::isNotBlank)
            ?: viewId?.substringAfterLast('/')?.takeIf(String::isNotBlank)
            ?: ""
        return source.replace(Regex("[\\p{Cc}\\s]+"), " ").trim().take(MAX_LABEL_CHARS)
    }
}
