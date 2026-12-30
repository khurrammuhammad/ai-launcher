package app.tiffin.launcher

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/** The one photo that the phone's camera is taking for a question. It is gone again once the question has its own copy. */
object Shots {
    private fun dir(ctx: Context) = File(ctx.cacheDir, "shots").apply { mkdirs() }
    private fun uri(ctx: Context, f: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".shots", f)

    /** An empty place for a new one. */
    fun fresh(ctx: Context): Uri {
        clear(ctx)
        val at = java.text.SimpleDateFormat("HH.mm.ss", java.util.Locale.US).format(java.util.Date())
        return uri(ctx, File(dir(ctx), "Photo $at.jpg").apply { createNewFile() })
    }

    /** Read from the folder, as Android may have ended AI Launcher while the camera was open. */
    fun taken(ctx: Context): Uri? = dir(ctx).listFiles()?.filter { it.length() > 0 }?.maxByOrNull { it.lastModified() }?.let { uri(ctx, it) }

    fun clear(ctx: Context) { dir(ctx).listFiles()?.forEach { it.delete() } }
}
