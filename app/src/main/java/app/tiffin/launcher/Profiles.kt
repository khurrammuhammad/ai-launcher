package app.tiffin.launcher

import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager

/** The work profile: which one it is, whether it is paused, and the mark its icons carry. */
object Profiles {
    private const val TWIN = 0xFF2F6BFF.toInt()
    private fun um(ctx: Context) = ctx.getSystemService(UserManager::class.java)

    /** False for the owner, and for second copies of apps that some phones keep in a profile of their own. */
    fun isWork(ctx: Context, u: UserHandle): Boolean {
        if (u == Process.myUserHandle()) return false
        if (Build.VERSION.SDK_INT < 35) return true
        return try {
            ctx.getSystemService(LauncherApps::class.java).getLauncherUserInfo(u)?.userType == UserManager.USER_TYPE_PROFILE_MANAGED
        } catch (_: Exception) { true }
    }

    /** True for the profile where a phone keeps second copies of apps, and false for Android's private space. */
    fun isTwin(ctx: Context, u: UserHandle): Boolean {
        if (u == Process.myUserHandle() || isWork(ctx, u)) return false
        if (Build.VERSION.SDK_INT < 35) return true
        return try {
            ctx.getSystemService(LauncherApps::class.java).getLauncherUserInfo(u)?.userType != UserManager.USER_TYPE_PROFILE_PRIVATE
        } catch (_: Exception) { false }
    }

    fun work(ctx: Context): UserHandle? = try {
        ctx.getSystemService(LauncherApps::class.java).profiles.firstOrNull { isWork(ctx, it) }
    } catch (_: Exception) { null }

    fun paused(ctx: Context): Boolean = try { work(ctx)?.let { um(ctx).isQuietModeEnabled(it) } ?: false } catch (_: Exception) { false }

    /** Pauses or wakes the work profile. Android lets the home app do this, and asks for the lock when it is needed. */
    fun pause(ctx: Context, on: Boolean): Boolean = try {
        work(ctx)?.let { um(ctx).requestQuietModeEnabled(on, it); true } ?: false
    } catch (_: Exception) { false }

    /** The icon with a small mark in the corner: a briefcase for work, two sheets for a second copy. */
    fun badged(b: Bitmap, mark: String): Bitmap {
        val out = b.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(out)
        val n = out.width
        val r = n * if (mark == "work") 0.19f else 0.23f
        val at = n - r
        c.drawCircle(at, at, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (mark == "work") ACCENT else TWIN })
        val g = (r * 0.62f).toInt()
        Glyph(mark, if (mark == "work") ON_ACCENT else -1).apply { setBounds(at.toInt() - g, at.toInt() - g, at.toInt() + g, at.toInt() + g) }.draw(c)
        return out
    }
}
