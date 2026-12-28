package app.tiffin.launcher

import android.app.Activity
import android.content.Intent

/**
 * Opens Discover in the Google app (its Home tab is the Discover feed); Back returns to the launcher.
 * Google's launcher-overlay service refuses launchers that are not part of the phone (it answers with a null binding), so the
 * feed can't be drawn in here. That is why a swipe opens [NewsPanel], unless the user prefers this. [FeedCurtain] follows the finger, and the Google app takes over from it without an animation.
 */
class GoogleFeed(private val act: Activity) {
    companion object {
        const val GSA = "com.google.android.googlequicksearchbox"
    }

    /** Starts the Google app on a fresh task rooted at its Home tab, so Back always lands on the launcher. */
    fun openDiscoverApp(): Boolean {
        val i = act.packageManager.getLaunchIntentForPackage(GSA) ?: return false
        return try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            act.startActivity(i, android.app.ActivityOptions.makeCustomAnimation(act, R.anim.appear, R.anim.stay).toBundle())
            true
        } catch (_: Exception) { false }
    }
}
