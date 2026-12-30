package app.tiffin.launcher

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * Turns the screen off like the power button (so fingerprint unlock still works).
 * It reads nothing from the screen. The one thing it is told is when another home app comes to the front, so that [Hold] can bring
 * ours back if the phone lost the user's choice.
 */
class SleepService : AccessibilityService() {
    private var homes = emptySet<String>()

    override fun onServiceConnected() { instance = this; listen() }

    /** Asks for the windows of other home apps, and of nothing else. */
    fun listen() {
        // Settings counts as a home app for the moment before the first unlock. Its other pages are none of our business.
        val list = Hold.others(this).filter { it.packageName != "com.android.settings" }
        homes = list.mapTo(HashSet()) { it.flattenToString() }
        val info = serviceInfo ?: return
        info.eventTypes = if (list.isEmpty()) 0 else AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        info.packageNames = list.map { it.packageName }.distinct().toTypedArray().ifEmpty { arrayOf(packageName) }
        serviceInfo = info
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if ("${event?.packageName}/${event?.className}" in homes) Hold.check(this, true)
    }

    override fun onInterrupt() {}
    override fun onUnbind(intent: android.content.Intent?): Boolean { if (instance === this) instance = null; return super.onUnbind(intent) }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    companion object { @Volatile var instance: SleepService? = null }
}
