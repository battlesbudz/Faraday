package com.battlesbudz.jarvis.v2.perception

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Rect
import com.battlesbudz.jarvis.v2.actions.LiveOperatedNode
import com.battlesbudz.jarvis.v2.actions.OperatedNodeBounds
import com.battlesbudz.jarvis.v2.display.OperatedDisplayIdentity

/** Read-only accessibility route. It never obtains a default-display root. */
class OperatedTreeAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
        super.onServiceConnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    /** API 33 supplies display-keyed windows; earlier APIs fail closed. */
    fun observe(identity: OperatedDisplayIdentity, readAtMs: Long = System.currentTimeMillis()): OperatedObservation? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val byDisplay = windowsOnAllDisplays
        val windows = byDisplay[identity.displayId].orEmpty()
        val ordered = windows.filter { belongsToOperatedDisplay(identity, it.displayId) }
            .sortedByDescending { it.isFocused || it.isActive }
        val candidates = mutableListOf<TreeWindowCandidate>()
        var packageName: String? = null
        for (window in ordered) {
            if (!belongsToOperatedDisplay(identity, window.displayId)) continue
            val root = try { window.root } catch (_: RuntimeException) { return null } ?: return null
            try {
                val currentPackage = root.packageName?.toString()?.takeIf(String::isNotBlank) ?: return null
                if (packageName == null) packageName = currentPackage
                if (currentPackage != packageName) continue
                candidates += readTree(root, identity.displayId, currentPackage) ?: return null
            } finally { root.recycle() }
        }
        val primaryPackage = packageName ?: return null
        val seen = mutableSetOf<String>()
        val nodes = candidates.flatMap { it.nodes }.filter { node ->
            val key = nodeKey(node)
            key == null || seen.add(key)
        }
        if (nodes.size > MAX_NODES) return null
        return createObservation(identity, TreeWindowCandidate(identity.displayId, primaryPackage, nodes), readAtMs)
    }

    /** Live bounds paired with the same focused, display-bound tree contract as observe(). */
    fun liveNodes(identity: OperatedDisplayIdentity): List<LiveOperatedNode> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyList()
        val windows = windowsOnAllDisplays[identity.displayId].orEmpty()
            .filter { belongsToOperatedDisplay(identity, it.displayId) }
            .sortedByDescending { it.isFocused || it.isActive }
        if (windows.isEmpty()) return emptyList()
        return try {
            val result = mutableListOf<LiveOperatedNode>()
            var visited = 0
            var complete = true
            var primaryPackage: String? = null
            fun walk(node: AccessibilityNodeInfo, depth: Int) {
                if (!complete) return
                if (visited >= MAX_NODES || depth > MAX_DEPTH) { complete = false; return }
                visited++
                val className = node.className?.toString().orEmpty()
                val text = (node.text ?: node.contentDescription)?.toString()?.trim()?.takeIf(String::isNotEmpty)
                val flags = buildSet {
                    if (node.isClickable) add("clickable")
                    if (node.isEditable) add("editable")
                    if (node.isEnabled) add("enabled")
                    if (node.isFocusable) add("focusable")
                    if (node.isFocused) add("focused")
                    if (node.isCheckable) add("checkable")
                    if (node.isChecked) add("checked")
                    if (node.isSelected) add("selected")
                    if (node.isScrollable) add("scrollable")
                    if (node.isPassword) add("password")
                }
                val isProgress = className.contains("ProgressBar", true) || className.contains("SeekBar", true) ||
                    className.contains("Slider", true)
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                val hasBounds = bounds.width() > 0 && bounds.height() > 0
                if (hasBounds && (text != null || node.viewIdResourceName != null || flags.isNotEmpty() || isProgress)) {
                    val emitted = LiveOperatedNode(className, node.viewIdResourceName, text, flags,
                        OperatedNodeBounds(bounds.left, bounds.top, bounds.right, bounds.bottom))
                    result += emitted
                    if (text != null || node.viewIdResourceName != null) {
                        var parent = try { node.parent } catch (_: RuntimeException) { null }
                        var ancestorDepth = 0
                        while (parent != null && ancestorDepth++ < 6 && complete) {
                            try {
                                if (visited >= MAX_NODES) { complete = false; break }
                                val parentBounds = Rect()
                                parent.getBoundsInScreen(parentBounds)
                                if (parentBounds.width() > 0 && parentBounds.height() > 0) {
                                    val parentFlags = buildSet {
                                        if (parent.isClickable) add("clickable")
                                        if (parent.isFocusable) add("focusable")
                                        if (parent.isEnabled) add("enabled")
                                    }
                                    result += LiveOperatedNode(parent.className?.toString().orEmpty(),
                                        parent.viewIdResourceName, null, parentFlags,
                                        OperatedNodeBounds(parentBounds.left, parentBounds.top, parentBounds.right, parentBounds.bottom))
                                }
                                val next = try { parent.parent } catch (_: RuntimeException) { null }
                                parent.recycle()
                                parent = next
                            } catch (_: RuntimeException) { parent?.recycle(); complete = false; break }
                        }
                        parent?.recycle()
                    }
                }
                for (index in 0 until node.childCount) {
                    if (!complete) break
                    if (visited >= MAX_NODES || depth >= MAX_DEPTH) { complete = false; break }
                    val child = try { node.getChild(index) } catch (_: RuntimeException) { null }
                    if (child == null) { complete = false; break }
                    try { walk(child, depth + 1) } finally { child.recycle() }
                }
            }
            for (window in windows) {
                if (!belongsToOperatedDisplay(identity, window.displayId)) continue
                val root = try { window.root } catch (_: RuntimeException) { null }
                if (root == null) { complete = false; break }
                try {
                    val currentPackage = root.packageName?.toString()?.takeIf(String::isNotBlank)
                    if (primaryPackage == null) primaryPackage = currentPackage
                    if (currentPackage == primaryPackage) walk(root, 0)
                } finally { root.recycle() }
                if (!complete) break
            }
            if (complete) result.distinctBy { liveNodeKey(it) }.takeIf { it.size <= MAX_NODES }.orEmpty() else emptyList()
        } catch (_: RuntimeException) { emptyList() }
    }

    fun displayForegroundPackages(): Map<Int, String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return emptyMap()
        return buildMap {
            val displays = windowsOnAllDisplays
            for (index in 0 until displays.size()) {
                val displayId = displays.keyAt(index)
                val windows = displays.valueAt(index)
                val window = windows.firstOrNull { it.isFocused || it.isActive } ?: continue
                val root = try { window.root } catch (_: RuntimeException) { null } ?: continue
                try { root.packageName?.toString()?.takeIf(String::isNotBlank)?.let { put(displayId, it) } }
                finally { root.recycle() }
            }
        }
    }

    private fun readTree(root: AccessibilityNodeInfo, displayId: Int, packageName: String): TreeWindowCandidate? {
        val nodes = mutableListOf<ObservedNode>()
        val seen = mutableSetOf<String>()
        var visited = 0
        var complete = true
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (!complete) return
            if (visited >= MAX_NODES || depth > MAX_DEPTH) { complete = false; return }
            visited++
            val className = node.className?.toString().orEmpty()
            val text = (node.text ?: node.contentDescription)?.toString()?.trim()?.takeIf(String::isNotEmpty)
            val flags = buildList {
                if (node.isClickable) add("clickable")
                if (node.isEditable) add("editable")
                if (node.isEnabled) add("enabled")
                if (node.isFocusable) add("focusable")
                if (node.isFocused) add("focused")
                if (node.isCheckable) add("checkable")
                if (node.isChecked) add("checked")
                if (node.isSelected) add("selected")
                if (node.isScrollable) add("scrollable")
                if (node.isPassword) add("password")
            }
            val isProgress = className.contains("ProgressBar", ignoreCase = true) ||
                className.contains("SeekBar", ignoreCase = true) || className.contains("Slider", ignoreCase = true)
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            if (bounds.width() > 0 && bounds.height() > 0 &&
                (text != null || node.viewIdResourceName != null || flags.isNotEmpty() || isProgress)) {
                nodes += ObservedNode(className, node.viewIdResourceName, text, flags)
                if (text != null || node.viewIdResourceName != null) {
                    var parent = try { node.parent } catch (_: RuntimeException) { null }
                    var ancestorDepth = 0
                    while (parent != null && ancestorDepth++ < 6) {
                        try {
                            if (visited >= MAX_NODES) { complete = false; break }
                            val parentBounds = Rect()
                            parent.getBoundsInScreen(parentBounds)
                            if (parentBounds.width() > 0 && parentBounds.height() > 0) {
                                val parentFlags = buildList {
                                    if (parent.isClickable) add("clickable")
                                    if (parent.isFocusable) add("focusable")
                                    if (parent.isEnabled) add("enabled")
                                }
                                nodes += ObservedNode(parent.className?.toString().orEmpty(), parent.viewIdResourceName,
                                    null, parentFlags)
                            }
                            val next = try { parent.parent } catch (_: RuntimeException) { null }
                            parent.recycle(); parent = next
                        } catch (_: RuntimeException) { parent?.recycle(); complete = false; break }
                    }
                    parent?.recycle()
                }
            }
            val count = node.childCount
            for (index in 0 until count) {
                if (!complete) break
                if (visited >= MAX_NODES || depth >= MAX_DEPTH) { complete = false; break }
                val child = try { node.getChild(index) } catch (_: RuntimeException) { null }
                if (child == null) { complete = false; break }
                try { walk(child, depth + 1) } finally { child.recycle() }
            }
        }
        return try {
            walk(root, 0)
            if (complete) TreeWindowCandidate(displayId, packageName, nodes.filter { node ->
                val key = nodeKey(node)
                key == null || seen.add(key)
            }) else null
        } catch (_: RuntimeException) {
            null
        }
    }

    companion object {
        private const val MAX_NODES = 300
        private const val MAX_DEPTH = 32
        @Volatile private var instance: OperatedTreeAccessibilityService? = null

        /** The caller must provide A2's identity; there is deliberately no display-0 default. */
        fun observeCurrent(identity: OperatedDisplayIdentity, readAtMs: Long = System.currentTimeMillis()): OperatedObservation? =
            instance?.observe(identity, readAtMs)

        fun observeLiveNodes(identity: OperatedDisplayIdentity): List<LiveOperatedNode> =
            instance?.liveNodes(identity).orEmpty()

        fun displayForegroundPackages(): Map<Int, String> = instance?.displayForegroundPackages().orEmpty()
    }

    private fun nodeKey(node: ObservedNode): String? =
        if (node.text == null && node.viewId == null) null else "${node.text}|${node.viewId}"
    private fun liveNodeKey(node: LiveOperatedNode): String = "${node.text}|${node.viewId}|${node.bounds}"
}
