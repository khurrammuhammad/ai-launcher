package app.tiffin.launcher

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * What went wrong lately: when AI Launcher stopped working and where in its code, and when the phone went to another home app.
 * It stays on the phone. The only way out is the Share button on [SlipsActivity], which shows all of it first.
 */
object Slips {
    /** [detail] is the place in the code. It has no names, messages or anything else from the phone in it. */
    class Slip(val at: Long, val what: String, val detail: String)

    private const val MOST = 12
    private const val SWITCHES = 30

    // Not behind the lock: a crash can come before the first unlock.
    private fun dir(ctx: Context) = File(ctx.createDeviceProtectedStorageContext().filesDir, "slips").apply { mkdirs() }
    private fun prefs(ctx: Context) = ctx.createDeviceProtectedStorageContext().getSharedPreferences("slips", Context.MODE_PRIVATE)

    /** Notes the place in the code when the app crashes, then lets Android do what it always does. */
    fun watch(ctx: Context) {
        val app = ctx.applicationContext
        val then = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val d = dir(app)
                File(d, "${System.currentTimeMillis()}.txt").writeText("AI Launcher ${versionOf(app)}\n" + clean(e.stackTraceToString()).take(12_000))
                d.listFiles()?.sortedByDescending { it.name }?.drop(MOST)?.forEach { it.delete() }
            } catch (_: Throwable) {}
            then?.uncaughtException(t, e)
        }
    }

    /** The phone went to another home app, or came back from it. */
    @Synchronized fun switched(ctx: Context, what: String) {
        val p = prefs(ctx)
        val old = p.getString("switches", "").orEmpty().lines().filter { it.isNotEmpty() }
        p.edit().putString("switches", (old + "${System.currentTimeMillis()} $what").takeLast(SWITCHES).joinToString("\n")).commit()
    }

    fun clear(ctx: Context) {
        dir(ctx).listFiles()?.forEach { it.delete() }
        prefs(ctx).edit().remove("switches").putLong("since", System.currentTimeMillis()).apply()
    }

    /** Newest first. Reads files, so not for the main thread. */
    fun all(ctx: Context): List<Slip> {
        val out = ArrayList<Slip>()
        val since = prefs(ctx).getLong("since", 0L)
        val own = dir(ctx).listFiles().orEmpty().mapNotNull { f -> f.nameWithoutExtension.toLongOrNull()?.let { t -> try { Slip(t, "Stopped working", f.readText()) } catch (_: Exception) { null } } }
        out += own
        try {
            for (i in ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 40)) {
                val what = when (i.reason) {
                    ApplicationExitInfo.REASON_CRASH -> if (own.any { kotlin.math.abs(it.at - i.timestamp) < 15_000 }) continue else "Stopped working"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Stopped working, in Android's own code"
                    ApplicationExitInfo.REASON_ANR -> "Didn't respond"
                    ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Couldn't start"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "Closed by the phone to free memory"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Closed by the phone for using too much"
                    else -> continue
                }
                if (i.timestamp < since) continue
                val trace = if (i.reason != ApplicationExitInfo.REASON_ANR) "" else try { i.traceInputStream?.bufferedReader()?.use { mainThread(it.lineSequence()) }.orEmpty() } catch (_: Exception) { "" }
                out += Slip(i.timestamp, what, clean(trace))
            }
        } catch (_: Exception) {}
        for (l in prefs(ctx).getString("switches", "").orEmpty().lines()) l.substringBefore(' ').toLongOrNull()?.let { out += Slip(it, l.substringAfter(' '), "") }
        return out.sortedByDescending { it.at }
    }

    fun report(ctx: Context, all: List<Slip>): String {
        val day = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        val head = "AI Launcher ${versionOf(ctx)}\nAndroid ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}, ${Build.DISPLAY}\nHome app now: ${if (QuickAction.isHome(ctx)) "AI Launcher" else "another one"}\n"
        return head + all.joinToString("") { "\n${day.format(Date(it.at))}  ${it.what}\n" + if (it.detail.isEmpty()) "" else it.detail.trim() + "\n" }
    }

    /** The part of Android's report that says what the app was busy with. The rest is about other threads. */
    internal fun mainThread(lines: Sequence<String>): String {
        val out = ArrayList<String>()
        for (l in lines) {
            if (out.isEmpty()) { if (l.startsWith("\"main\"")) out += "main" }
            else if (l.isBlank() || out.size > 60) break
            else if (l.trim().startsWith("at ") || l.trim().startsWith("native:")) out += l.trim()
        }
        return out.joinToString("\n")
    }

    /** Messages of errors can quote anything, such as an address or a key. Only the kinds of error and the places in the code are kept. */
    internal fun clean(trace: String): String = trace.lines().mapNotNull { l ->
        val s = l.trim()
        when {
            s.startsWith("at ") || s.startsWith("native: #") || s.startsWith("... ") || s == "main" -> s
            else -> KIND.find(s)?.let { (it.groupValues[1] + it.groupValues[2]) }
        }
    }.joinToString("\n")
    private val KIND = Regex("^((?:Caused by: |Suppressed: )?)((?:[a-zA-Z_][\\w$]*\\.)+[\\w$]*(?:Exception|Error|Throwable|Crash|Failure)[\\w$]*)(?=:|$)")
}
