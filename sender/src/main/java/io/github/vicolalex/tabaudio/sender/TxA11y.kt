package io.github.vicolalex.tabaudio.sender

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Serviciu de accesibilitate (activat prin adb) folosit doar ca să apăsăm pe mini-playerul
 * Spotify. Vede toate ferestrele (și pe cea din split care nu e activă) și știe apăsa pe un
 * element după text, inclusiv în interfețele Compose (fără id-uri de view).
 */
class TxA11y : AccessibilityService() {
    companion object {
        @Volatile var instance: TxA11y? = null
        const val COMPONENT = "io.github.vicolalex.tabaudio.sender/io.github.vicolalex.tabaudio.sender.TxA11y"
    }

    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** Ecranul mare al melodiei e deja deschis (are bara de progres / butonul mare de play)? */
    fun nowPlayingOpen(pkg: String): Boolean = windows.mapNotNull { it.root }.filter { it.packageName == pkg }.any { r ->
        listOf("track_seekbar", "nowplaying_elements_playpause_button").any { id ->
            r.findAccessibilityNodeInfosByViewId("$pkg:id/$id").any { it.isVisibleToUser }
        }
    }

    /** Apasă pe titlul melodiei din bara de jos a Spotify. Întoarce o descriere a rezultatului. */
    fun clickNowPlaying(pkg: String, title: String): String {
        val roots = windows.mapNotNull { it.root }.filter { it.packageName == pkg }
        if (roots.isEmpty()) return "Spotify window not visible (${windows.size} windows)"
        val hits = ArrayList<Pair<AccessibilityNodeInfo, Rect>>()
        for (r in roots) {
            val win = Rect().also { r.getBoundsInScreen(it) }
            for (n in r.findAccessibilityNodeInfosByText(title)) {
                val b = Rect().also { n.getBoundsInScreen(it) }
                // doar în jumătatea de jos a ferestrei (mini-playerul, nu listele de sus)
                if (n.isVisibleToUser && b.centerY() > win.centerY()) hits.add(n to b)
            }
        }
        val (node, b) = hits.maxByOrNull { it.second.bottom } ?: return "title \"$title\" not shown at the bottom of Spotify"
        var c: AccessibilityNodeInfo? = node
        while (c != null && !c.isClickable) c = c.parent
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "tapped (click) at ${b.centerX()},${b.centerY()}"
        // fără element apăsabil: atingere la coordonate
        val p = Path().apply { moveTo(b.centerX().toFloat(), b.centerY().toFloat()) }
        val ok = dispatchGesture(GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 60)).build(), null, null)
        return if (ok) "tapped (gesture) at ${b.centerX()},${b.centerY()}" else "gesture failed"
    }
}
