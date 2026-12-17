package dev.miniskye

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class Element(val label: String, val kind: String, val bounds: Rect, val tappable: Boolean)

fun List<Element>.at(x: Int, y: Int) =
    filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.width() * it.bounds.height() }

/** Small models are better at copying a name than at copying coordinates. */
fun List<Element>.named(name: String): Element? {
    val tappable = filter { it.tappable }
    return tappable.firstOrNull { it.label.equals(name, true) || (it.label + it.kind).equals(name, true) }
        ?: tappable.filter { it.label.contains(name, true) }.minByOrNull { it.label.length }
}

/** Everything with a name or a use on the screen, except in our own overlay. */
fun AccessibilityService.elementsOnScreen(screen: Rect): List<Element> {
    val found = mutableListOf<Element>()
    fun visit(node: AccessibilityNodeInfo) {
        if (!node.isVisibleToUser) return
        val bounds = Rect().also(node::getBoundsInScreen)
        val tappable = node.isClickable || node.isEditable || node.isCheckable
        if (bounds.intersect(screen) && (tappable || !node.text.isNullOrEmpty())) {
            val label = label(node).replace('\n', ' ').take(80)
            val kind = when {
                node.isEditable && node.isFocused -> " [text field, focused]"
                node.isEditable -> " [text field]"
                node.isCheckable -> if (node.isChecked) " [on]" else " [off]"
                else -> ""
            }
            if (label.isNotEmpty() || kind.isNotEmpty()) found += Element(label, kind, bounds, tappable)
        }
        for (i in 0 until node.childCount) node.getChild(i)?.let(::visit)
    }
    for (window in windows) {
        val root = window.root ?: continue
        if (root.packageName != packageName || window.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) visit(root)
    }
    return found
}

/** A row often has no label of its own, so use the words inside it. */
private fun label(node: AccessibilityNodeInfo): String {
    if (node.isPassword) return "password"
    val own = node.contentDescription?.takeIf { it.isNotBlank() } ?: node.text?.takeIf { it.isNotBlank() }
    if (own != null) return own.toString()
    return (0 until node.childCount).mapNotNull { node.getChild(it) }
        .map(::label).filter { it.isNotEmpty() }.joinToString(", ")
}
