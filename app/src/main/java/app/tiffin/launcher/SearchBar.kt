package app.tiffin.launcher

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder

// ---- what the user chose for the search bar on the home screen

/** 0 top of the screen, 1 under the clock, 2 above the dock, 3 below the dock, 4 not shown. */
var Store.searchPos: Int
    get() = sp.getInt("searchPos", 2).coerceIn(0, 4)
    set(v) = sp.edit().putInt("searchPos", v).apply()
/** 0 glass, 1 solid, 2 outline, 3 no background. */
var Store.searchStyle: Int
    get() = sp.getInt("searchStyle", 0).coerceIn(0, 3)
    set(v) = sp.edit().putInt("searchStyle", v).apply()
/** 0 round, 1 soft corners, 2 nearly square. */
var Store.searchShape: Int
    get() = sp.getInt("searchShape", 0).coerceIn(0, 2)
    set(v) = sp.edit().putInt("searchShape", v).apply()
/** 0 narrow, 1 as wide as the dock, 2 full width. */
var Store.searchWidth: Int
    get() = sp.getInt("searchWidth", 0).coerceIn(0, 2)
    set(v) = sp.edit().putInt("searchWidth", v).apply()
var Store.searchHeight: Int
    get() = sp.getInt("searchHeight", 1).coerceIn(0, 2)
    set(v) = sp.edit().putInt("searchHeight", v).apply()
/** 0 Google, 1 the search in AI Launcher's drawer, 2 the AI page. */
var Store.searchTap: Int
    get() = sp.getInt("searchTap", 0).coerceIn(0, 2)
    set(v) = sp.edit().putInt("searchTap", v).apply()
var Store.searchHint: String
    get() = sp.getString("searchHint", "Search") ?: ""
    set(v) = sp.edit().putString("searchHint", v).apply()
/** Which buttons are on the bar: any of ask, lens and mic. */
var Store.searchIcons: Set<String>
    get() = (sp.getString("searchIcons", "ask,lens,mic") ?: "").split(',').filter { it.isNotEmpty() }.toSet()
    set(v) = sp.edit().putString("searchIcons", v.joinToString(",")).apply()

/** Changes when anything above does. */
fun Store.searchLook() = "$searchPos $searchStyle $searchShape $searchWidth $searchHeight $searchTap $searchIcons $searchHint"

/** The search bar itself. The settings show the same one as a preview. */
class SearchPill(ctx: Context) : LinearLayout(ctx) {
    private val find = ImageView(ctx).apply { setImageResource(R.drawable.ic_search) }
    private val hint = text(ctx, "", 15f, 0).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END; typeface = Fonts.sans }
    private fun button(pad: Int, said: String) = ImageView(context).apply { context.dpi(pad).let { p -> setPadding(p, p, p, p) }; contentDescription = said }
    val ask = button(10, "Ask AI")
    val lens = button(9, "Google Lens").apply { setImageResource(R.drawable.ic_lens) }
    val mic = button(9, "Voice search").apply { setImageResource(R.drawable.ic_mic) }
    /** False when this phone has no Lens. */
    var hasLens = true

    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        addView(find, LayoutParams(dpi(20), dpi(20)).apply { leftMargin = dpi(18); rightMargin = dpi(10) })
        addView(hint, LayoutParams(0, -2, 1f))
        for (v in listOf(ask, lens, mic)) addView(v, LayoutParams(dpi(42), -1))
        setPadding(0, 0, dpi(6), 0)
    }

    override fun setPressed(pressed: Boolean) { val was = isPressed; super.setPressed(pressed); if (was != pressed) pressShrink(pressed) }

    fun tall(store: Store) = dpi(intArrayOf(40, 46, 56)[store.searchHeight])
    fun side(store: Store) = dpi(intArrayOf(56, 26, 14)[store.searchWidth])

    fun style(store: Store, look: Look) {
        val r = when (store.searchShape) { 0 -> tall(store) / 2f; 1 -> context.dp(14f); else -> context.dp(5f) }
        background = when (store.searchStyle) {
            0 -> GlassDrawable(look, r)
            1 -> rect(if (look.light) 0xF7FFFFFF.toInt() else 0xF71E2027.toInt(), r)
            2 -> GradientDrawable().apply { cornerRadius = r; setStroke(context.dpi(1) + 1, look.sub) } as Drawable
            else -> null
        }
        find.setColorFilter(look.sub); mic.setColorFilter(look.text); lens.setColorFilter(look.text)
        ask.setImageDrawable(Glyph("spark", look.text))
        hint.setTextColor(look.sub); hint.text = store.searchHint
        contentDescription = store.searchHint.ifEmpty { "Search" }
        if (store.searchStyle >= 2) hint.softShadow(look) else hint.setShadowLayer(0f, 0f, 0f, 0)
        val on = store.searchIcons
        ask.visibility = if ("ask" in on) View.VISIBLE else View.GONE
        lens.visibility = if ("lens" in on && hasLens) View.VISIBLE else View.GONE
        mic.visibility = if ("mic" in on) View.VISIBLE else View.GONE
    }
}

class SearchBarActivity : PageActivity() {
    override fun title() = "Search bar"

    override fun fill(col: LinearLayout) {
        val stage = FrameLayout(this).apply { background = rect(0xFF3C4A63.toInt(), dp(24f)) }
        val pill = SearchPill(this)
        stage.addView(pill)
        fun preview() {
            pill.style(store, Look(false))
            pill.alpha = if (store.searchPos == 4) 0.3f else 1f
            pill.layoutParams = FrameLayout.LayoutParams(-1, pill.tall(store), Gravity.CENTER).apply { marginStart = pill.side(store); marginEnd = marginStart }
        }
        preview()
        col.addView(stage, LinearLayout.LayoutParams(-1, dpi(112)).apply { topMargin = dpi(6); bottomMargin = dpi(6) })
        card(col, "Place") {
            val spots = listOf("At the top", "Under the clock", "Above the dock", "Below the dock", "Not shown")
            link("On the home screen", spots[store.searchPos]) {
                showPicker(this@SearchBarActivity, pal, "Search bar", spots.mapIndexed { i, s -> PickRow(i.toString(), s, null) }, false, setOf(store.searchPos.toString())) { k ->
                    k.firstOrNull()?.toIntOrNull()?.let { store.searchPos = it; build() }
                }
            }
        }
        card(col, "Look") {
            choice("Background", listOf("Glass", "Solid", "Outline", "None"), store.searchStyle) { store.searchStyle = it; preview() }
            choice("Corners", listOf("Round", "Soft", "Square"), store.searchShape) { store.searchShape = it; preview() }
            choice("Width", listOf("Narrow", "Dock", "Full"), store.searchWidth) { store.searchWidth = it; preview() }
            choice("Height", listOf("Slim", "Medium", "Tall"), store.searchHeight) { store.searchHeight = it; preview() }
            link("Text", store.searchHint.ifEmpty { "None" }, false) { words() }
        }
        card(col, "What it does") {
            choice("A tap opens", listOf("Google", "App search", "Ask AI"), store.searchTap) { store.searchTap = it }
            for ((k, name) in listOf("ask" to "Ask AI button", "lens" to "Google Lens button", "mic" to "Voice search button"))
                toggle(name, null, k in store.searchIcons) { on -> store.searchIcons = if (on) store.searchIcons + k else store.searchIcons - k; preview() }
        }
        note(col, "On the home screen you can also hold the search bar and drag it to another place.")
    }

    private fun words() {
        val box = FrameLayout(this).apply { setPadding(dpi(24), dpi(8), dpi(24), 0) }
        val input = EditText(this).apply { setSingleLine(true); hint = "Leave empty for no text"; setText(store.searchHint); setSelection(text.length); filters = arrayOf(android.text.InputFilter.LengthFilter(30)) }
        box.addView(input, FrameLayout.LayoutParams(-1, -2))
        MaterialAlertDialogBuilder(this).setTitle("Text on the search bar").setView(box)
            .setPositiveButton("Save") { _, _ -> store.searchHint = input.text.toString().trim(); build() }.setNegativeButton("Cancel", null).show()
    }
}
