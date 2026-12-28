package app.tiffin.launcher

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RemoteViews
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Size of a widget in launcher cells (70 dp each), the way the system works it out. */
fun widgetCells(ctx: Activity, p: AppWidgetProviderInfo): Pair<Int, Int> {
    val d = ctx.resources.displayMetrics.density
    fun cells(px: Int, target: Int): Int =
        if (target > 0) target else Math.ceil(((px / d) + 30f) / 70f.toDouble()).toInt().coerceAtLeast(1)
    return cells(p.minWidth, p.targetCellWidth) to cells(p.minHeight, p.targetCellHeight)
}

/**
 * One UI style widget picker: apps in a list, each opening to its widgets with a preview image and the size in cells.
 * A widget's preview layout is drawn where it has one, else its preview image, else its app icon.
 */
fun showWidgetPicker(act: Activity, pal: Pal, awm: AppWidgetManager, only: String? = null, name: String? = null, user: android.os.UserHandle? = null, onPick: (AppWidgetProviderInfo) -> Unit) {
    val pm = act.packageManager
    class Group(val key: String, val pkg: String, val label: String, val widgets: List<AppWidgetProviderInfo>)
    class Header(val g: Group, val count: Int, val open: Boolean)

    val me = android.os.Process.myUserHandle()
    val every = act.getSystemService(android.content.pm.LauncherApps::class.java).profiles.flatMap { u -> try { awm.getInstalledProvidersForProfile(u) } catch (_: Exception) { emptyList() } }
    val groups = every.filter { (only == null || it.provider.packageName == only) && (user == null || it.profile == user) }
        .groupBy { it.provider.packageName to it.profile }.map { (who, list) ->
        val (pkg, u) = who
        val label = try { pm.getApplicationLabel(act.getSystemService(android.content.pm.LauncherApps::class.java).getApplicationInfo(pkg, 0, u)).toString() } catch (_: Exception) { pkg }
        Group("$pkg@$u", pkg, if (u == me) label else "$label (work)", list.sortedBy { it.loadLabel(pm).lowercase() })
    }.sortedBy { it.label.lowercase() }

    val expanded = HashSet<String>()
    if (only != null) groups.forEach { expanded.add(it.key) }
    var rows: List<Any> = emptyList()
    var query = ""
    fun rebuild() {
        val q = query.trim().lowercase()
        val out = ArrayList<Any>()
        for (g in groups) {
            val ws = if (q.isEmpty() || g.label.lowercase().contains(q)) g.widgets
                else g.widgets.filter { it.loadLabel(pm).lowercase().contains(q) }
            if (ws.isEmpty()) continue
            val open = q.isNotEmpty() || g.key in expanded
            out.add(Header(g, ws.size, open))
            if (open) out.addAll(ws)
        }
        rows = out
    }
    rebuild()

    val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dpi(16), act.dpi(4), act.dpi(16), 0) }
    val field = SearchField(act, pal, "Search widgets")
    val holder = FrameLayout(act)
    if (only != null) holder.visibility = View.GONE
    holder.addView(field, FrameLayout.LayoutParams(-1, act.dpi(48)))
    holder.addView(ImageView(act).apply { setImageResource(R.drawable.ic_search); setColorFilter(pal.onSurfaceVariant) },
        FrameLayout.LayoutParams(act.dpi(22), act.dpi(22)).apply { gravity = Gravity.CENTER_VERTICAL; leftMargin = act.dpi(14) })
    box.addView(holder, LinearLayout.LayoutParams(-1, act.dpi(48)).apply { bottomMargin = act.dpi(8) })
    val lv = ListView(act).apply { divider = null; isVerticalScrollBarEnabled = false; selector = android.graphics.drawable.ColorDrawable(0) }
    val h = (act.resources.displayMetrics.heightPixels * 0.62f).toInt()
    // Android only lists work widgets that the app in charge of the work profile has allowed.
    if (only == null && Profiles.work(act) != null && every.none { it.profile != me }) box.addView(text(act,
        if (try { pm.getPackageInfo("net.typeblog.shelter", 0); true } catch (_: Exception) { false })
            "To add work widgets, open Shelter, tap the work app and turn on Allow Widgets in Main Profile. They show up here after that."
        else "Work widgets show up here once the app or company that manages your work profile allows them.",
        13f, pal.onSurfaceVariant).apply { setPadding(act.dpi(4), act.dpi(2), act.dpi(4), act.dpi(10)) })
    box.addView(lv, LinearLayout.LayoutParams(-1, h))

    val previews = HashMap<String, Drawable?>()
    fun previewOf(p: AppWidgetProviderInfo): Drawable? = previews.getOrPut(p.provider.flattenToString()) { buildPreview(act, awm, p) }

    var dialog: androidx.appcompat.app.AlertDialog? = null
    val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(i: Int) = rows[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getViewTypeCount() = 2
        override fun getItemViewType(i: Int) = if (rows[i] is Header) 0 else 1
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val r = rows[i]
            if (r is Header) return headerView(act, pal, pm, r.g.pkg, r.g.label, r.count, r.open)
            val p = r as AppWidgetProviderInfo
            val card = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                background = rect(pal.surfaceContainerHigh, act.dp(18f))
                setPadding(act.dpi(12), act.dpi(12), act.dpi(12), act.dpi(12))
            }
            val img = ImageView(act).apply { scaleType = ImageView.ScaleType.FIT_CENTER; adjustViewBounds = true; maxHeight = act.dpi(150) }
            val pv = previewOf(p)
            if (pv != null) img.setImageDrawable(pv)
            else {
                img.setImageDrawable(try { p.loadIcon(act, 0) } catch (_: Exception) { null })
                img.layoutParams = LinearLayout.LayoutParams(act.dpi(56), act.dpi(56))
            }
            // Previews are see-through and drawn in black or in white, so they get a middle grey that shows both.
            val imgBox = FrameLayout(act).apply {
                if (pv != null) { background = rect(0xFF7B808C.toInt(), act.dp(12f)); setPadding(act.dpi(10), act.dpi(10), act.dpi(10), act.dpi(10)) }
            }
            imgBox.addView(img, FrameLayout.LayoutParams(if (pv != null) -1 else act.dpi(56), if (pv != null) -2 else act.dpi(56)).apply { gravity = Gravity.CENTER })
            card.addView(imgBox, LinearLayout.LayoutParams(-1, -2))
            card.addView(text(act, p.loadLabel(pm), 15f, pal.onSurface, true).apply { setPadding(0, act.dpi(10), 0, 0); gravity = Gravity.CENTER })
            val (cw, ch) = widgetCells(act, p)
            card.addView(text(act, "$cw × $ch", 13f, pal.onSurfaceVariant).apply { setPadding(0, act.dpi(2), 0, 0); gravity = Gravity.CENTER })
            return FrameLayout(act).apply {
                setPadding(act.dpi(4), act.dpi(4), act.dpi(4), act.dpi(4))
                addView(card, FrameLayout.LayoutParams(-1, -2))
            }
        }
    }
    lv.adapter = adapter
    lv.setOnItemClickListener { _, _, i, _ ->
        when (val r = rows[i]) {
            is Header -> {
                if (!expanded.remove(r.g.key)) expanded.add(r.g.key)
                rebuild(); adapter.notifyDataSetChanged()
                if (r.g.key in expanded) lv.post { lv.smoothScrollToPositionFromTop(i, 0, 200) }
            }
            is AppWidgetProviderInfo -> { dialog?.dismiss(); onPick(r) }
        }
    }
    field.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable?) { query = s.toString(); rebuild(); adapter.notifyDataSetChanged() }
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })

    val d = MaterialAlertDialogBuilder(act).setTitle(if (name != null) "$name widgets" else "Add widget").setView(box).setNegativeButton("Cancel", null).create()
    dialog = d
    d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    d.show()
}

private fun headerView(act: Activity, pal: Pal, pm: android.content.pm.PackageManager, pkg: String, label: String, count: Int, open: Boolean): View {
    val row = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(act.dpi(4), act.dpi(10), act.dpi(4), act.dpi(10))
    }
    row.addView(ImageView(act).apply { setImageDrawable(try { pm.getApplicationIcon(pkg) } catch (_: Exception) { null }) },
        LinearLayout.LayoutParams(act.dpi(40), act.dpi(40)).apply { rightMargin = act.dpi(14) })
    val tv = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
    tv.addView(text(act, label, 16f, pal.onSurface, true))
    tv.addView(text(act, if (count == 1) "1 widget" else "$count widgets", 13f, pal.onSurfaceVariant).apply { setPadding(0, act.dpi(2), 0, 0) })
    row.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
    row.addView(text(act, if (open) "▴" else "▾", 16f, pal.onSurfaceVariant))
    return row
}

/** Picture of what the widget looks like: its preview layout if it has one, else its preview image. */
private fun buildPreview(act: Activity, awm: AppWidgetManager, p: AppWidgetProviderInfo): Drawable? {
    val d = act.resources.displayMetrics.density
    val (cw, ch) = widgetCells(act, p)
    val w = (((70 * cw - 30) * d).toInt()).coerceIn(act.dpi(70), act.dpi(340))
    val h = (((70 * ch - 30) * d).toInt()).coerceIn(act.dpi(40), act.dpi(260))
    fun draw(rv: RemoteViews): Drawable? = try {
        val v = rv.apply(act, FrameLayout(act))
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        BitmapDrawable(act.resources, bmp)
    } catch (_: Throwable) { null }

    if (p.previewLayout != 0) draw(RemoteViews(p.provider.packageName, p.previewLayout))?.let { return it }
    try { p.loadPreviewImage(act, 0)?.let { return it } } catch (_: Throwable) {}
    try {
        val rv = awm.getWidgetPreview(p.provider, p.profile, AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN)
        if (rv != null) draw(rv)?.let { return it }
    } catch (_: Throwable) {}
    return null
}
