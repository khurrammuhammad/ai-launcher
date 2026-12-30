package app.tiffin.launcher

import android.app.Activity
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class PickRow(val key: String, val title: String, val subtitle: String? = null, val icon: Drawable? = null, /** For an app, whose icon is drawn when the row comes into sight. */ val app: AppEntry? = null)

/** Rows for apps. Drawing every icon up front would keep the screen frozen for seconds. */
fun appRows(apps: List<AppEntry>): List<PickRow> = apps.map { PickRow(it.key, it.label, it.home, app = it) }

/**
 * A searchable list dialog. Single mode picks on tap; multi mode shows checkboxes and a confirm button.
 * The search box stays unfocused (no keyboard) until it is tapped.
 */
fun showPicker(
    act: Activity, pal: Pal, title: String, rows: List<PickRow>, multi: Boolean,
    selected: Set<String> = emptySet(), positive: String = "Done", onDone: (List<String>) -> Unit
) {
    val sel = LinkedHashSet(selected)
    var shown: List<PickRow> = rows

    val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(act.dpi(20), act.dpi(4), act.dpi(20), 0) }
    val field = SearchField(act, pal, "Search")
    val holder = FrameLayout(act)
    holder.addView(field, FrameLayout.LayoutParams(-1, act.dpi(48)))
    holder.addView(ImageView(act).apply { setImageResource(R.drawable.ic_search); setColorFilter(pal.onSurfaceVariant) },
        FrameLayout.LayoutParams(act.dpi(22), act.dpi(22)).apply { gravity = Gravity.CENTER_VERTICAL; leftMargin = act.dpi(14) })
    box.addView(holder, LinearLayout.LayoutParams(-1, act.dpi(48)).apply { bottomMargin = act.dpi(8) })
    val lv = ListView(act).apply { divider = null; isVerticalScrollBarEnabled = false }
    box.addView(lv, LinearLayout.LayoutParams(-1, act.dpi(if (rows.size > 5) 360 else 64 * rows.size.coerceAtLeast(2))))

    var dialog: androidx.appcompat.app.AlertDialog? = null
    val adapter = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(i: Int) = shown[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, convert: View?, parent: ViewGroup): View {
            val r = shown[i]
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(act.dpi(4), act.dpi(8), act.dpi(4), act.dpi(8))
            }
            if (r.icon != null || r.app != null) row.addView(ImageView(act).apply {
                val themed = Store.get(act).themed
                val d = r.icon ?: r.app?.let { IconCache.peek(it, pal, themed) }
                if (d != null) setImageDrawable(d) else r.app?.let { IconCache.loadAsync(act, it, pal, themed) { p -> setImageDrawable(p) } }
            }, LinearLayout.LayoutParams(act.dpi(40), act.dpi(40)).apply { rightMargin = act.dpi(14) })
            val tv = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            tv.addView(text(act, r.title, 16f, pal.onSurface))
            if (r.subtitle != null) tv.addView(text(act, r.subtitle, 13f, pal.onSurfaceVariant).apply { setPadding(0, act.dpi(2), 0, 0) })
            row.addView(tv, LinearLayout.LayoutParams(0, -2, 1f))
            if (multi) row.addView(CheckBox(act).apply { isChecked = r.key in sel; isClickable = false; isFocusable = false })
            return row
        }
    }
    lv.adapter = adapter
    lv.setOnItemClickListener { _, _, i, _ ->
        val r = shown[i]
        if (multi) {
            if (!sel.remove(r.key)) sel.add(r.key)
            adapter.notifyDataSetChanged()
        } else {
            dialog?.dismiss()
            onDone(listOf(r.key))
        }
    }
    field.addTextChangedListener(object : TextWatcher {
        override fun afterTextChanged(s: Editable?) {
            val q = s.toString().trim().lowercase()
            shown = if (q.isEmpty()) rows else rows.filter { it.title.lowercase().contains(q) || (it.subtitle?.lowercase()?.contains(q) == true) }
            adapter.notifyDataSetChanged()
        }
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    })

    val b = MaterialAlertDialogBuilder(act).setTitle(title).setView(box)
        .setNegativeButton("Cancel", null)
    if (multi) b.setPositiveButton(positive) { _, _ -> onDone(sel.toList()) }
    val d = b.create()
    dialog = d
    d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    d.show()
}
