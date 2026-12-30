package app.tiffin.launcher

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.view.View
import java.util.Locale

class AppEntry(val info: LauncherActivityInfo, val serial: Long, /** What the app calls itself. */ val own: String, val work: Boolean = false, /** A second copy that the phone keeps beside the first. */ val twin: Boolean = false) {
    val pkg: String get() = info.componentName.packageName
    val cls: String get() = info.componentName.className
    val user: UserHandle get() = info.user
    val key: String = "${info.componentName.packageName}/${info.componentName.className}@$serial"
    /** What the user calls it. */
    val label: String get() = Icons.names[key] ?: own
    /** Where it lives, when that isn't the usual place. */
    val home: String? get() = if (work) "Work profile" else if (twin) "Cloned app" else null
    /** What launches are counted under. The same app at work is counted apart. */
    val useKey: String get() = if (work) "$pkg@$serial" else pkg
    val component: ComponentName get() = info.componentName
}

object AppRepo {
    @Volatile var apps: List<AppEntry> = emptyList()
        private set

    /** True once every app has been read; before that [apps] holds only the ones the home screen needs. */
    @Volatile var complete = false
        private set

    /**
     * Reads just the given apps (package to profile), so the home screen can draw at once after a restart. The full
     * list takes about half a second, and [load] reads it off the main thread afterwards.
     */
    fun loadFirst(ctx: Context, wanted: Set<Pair<String, Long>>) {
        val la = launcherApps(ctx)
        val um = ctx.getSystemService(Context.USER_SERVICE) as UserManager
        val out = LinkedHashMap<String, AppEntry>()
        for ((pkg, serial) in wanted) {
            val user = um.getUserForSerialNumber(serial) ?: Process.myUserHandle()
            val s = um.getSerialNumberForUser(user)
            try {
                val work = Profiles.isWork(ctx, user); val twin = Profiles.isTwin(ctx, user)
                for (ai in la.getActivityList(pkg, user)) AppEntry(ai, s, ai.label?.toString() ?: pkg, work, twin).let { out[it.key] = it }
            } catch (_: Exception) {
            }
        }
        if (!complete) apps = out.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    /** Puts the list in order again after an app got another name. */
    @Synchronized fun sort() { apps = apps.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }) }

    /** Reads every app of every profile. */
    @Synchronized fun load(ctx: Context): List<AppEntry> {
        val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps
        val um = ctx.getSystemService(Context.USER_SERVICE) as UserManager
        val out = ArrayList<AppEntry>()
        for (u in la.profiles) {
            val serial = um.getSerialNumberForUser(u)
            val work = Profiles.isWork(ctx, u); val twin = Profiles.isTwin(ctx, u)
            for (ai in try { la.getActivityList(null, u) } catch (_: Exception) { emptyList() }) {
                if (ai.componentName.packageName == ctx.packageName) continue
                out.add(AppEntry(ai, serial, ai.label?.toString() ?: ai.componentName.packageName, work, twin))
            }
        }
        out.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        apps = out
        complete = true
        return out
    }

    /**
     * Reads one package again and swaps it into the list. Returns the entries that look different now, or null when
     * nothing on screen can have changed (packages without a launcher icon, or an update that kept name and icon).
     * Call it off the main thread.
     */
    @Synchronized fun refreshPackage(ctx: Context, pkg: String, user: UserHandle, pal: Pal, themed: Boolean): Set<String>? {
        if (pkg == ctx.packageName) return null
        val um = ctx.getSystemService(Context.USER_SERVICE) as UserManager
        val serial = um.getSerialNumberForUser(user)
        val fresh = try {
            launcherApps(ctx).getActivityList(pkg, user).let { l -> val work = Profiles.isWork(ctx, user); val twin = Profiles.isTwin(ctx, user); l.map { AppEntry(it, serial, it.label?.toString() ?: pkg, work, twin) } }
        } catch (_: Exception) { emptyList() }
        val old = apps.filter { it.pkg == pkg && it.serial == serial }
        if (fresh.isEmpty() && old.isEmpty()) return null
        val changed = HashSet<String>()
        val before = old.associateBy { it.key }
        for (e in fresh) {
            val o = before[e.key]
            val iconChanged = IconCache.refresh(ctx, e, pal, themed)
            if (o == null || o.label != e.label || iconChanged) changed.add(e.key)
        }
        for (o in old) if (fresh.none { it.key == o.key }) { changed.add(o.key); IconCache.forget(o.key) }
        val next = ArrayList(apps.filter { !(it.pkg == pkg && it.serial == serial) })
        next.addAll(fresh)
        next.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
        apps = next
        return if (changed.isEmpty()) null else changed
    }

    fun find(pkg: String?, cls: String?, serial: Long): AppEntry? =
        apps.firstOrNull { it.pkg == pkg && it.cls == cls && it.serial == serial }
            // An app whose main screen was renamed by an update is still the same app, but never the one in another profile.
            ?: apps.firstOrNull { it.pkg == pkg && it.serial == serial }

    fun findByKey(key: String?): AppEntry? = apps.firstOrNull { it.key == key }

    fun visible(store: Store): List<AppEntry> = apps.filter { it.key !in store.hidden }

    fun launcherApps(ctx: Context) = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as LauncherApps

    fun launch(ctx: Context, e: AppEntry, v: View?, at: Rect? = null) {
        Badges.opened(ctx.applicationContext, e.pkg, e.serial)
        try {
            launcherApps(ctx).startMainActivity(e.component, e.user, v?.let { onScreen(it, at) }, v?.let { scaleUp(it, at) })
        } catch (_: Exception) {
        }
    }

    /** Opens from the tapped spot: [at] is a part of [v], in the view's own coordinates. */
    private fun scaleUp(v: View, at: Rect?): android.os.Bundle {
        val r = at ?: Rect(0, 0, v.width, v.height)
        return android.app.ActivityOptions.makeScaleUpAnimation(v, r.left, r.top, r.width(), r.height()).toBundle()
    }

    private fun onScreen(v: View, at: Rect?): Rect {
        val r = rectOf(v)
        return if (at == null) r else Rect(r.left + at.left, r.top + at.top, r.left + at.right, r.top + at.bottom)
    }

    fun rectOf(v: View): Rect {
        val loc = IntArray(2); v.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    fun appInfo(ctx: Context, e: AppEntry) {
        try {
            launcherApps(ctx).startAppDetailsActivity(e.component, e.user, null, null)
        } catch (_: Exception) {
        }
    }

    /** Shortcuts an app publishes (long-press menu). Needs the default-home role, so it fails soft. */
    fun shortcuts(ctx: Context, pkg: String, user: UserHandle): List<ShortcutInfo> = try {
        val q = LauncherApps.ShortcutQuery()
            .setPackage(pkg)
            .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST)
        val all = (launcherApps(ctx).getShortcuts(q, user) ?: emptyList()).filter { it.isEnabled }.sortedBy { it.rank }
        val out = ArrayList<ShortcutInfo>()
        for (s in all) if (out.none { sameShortcut(it, s) }) out.add(s)
        out.take(4)
    } catch (_: Exception) {
        emptyList()
    }

    /**
     * True when two entries are copies of one shortcut. Two that the app itself published separately stay apart,
     * even with the same name: they can open different things, and Android does not let a launcher see what.
     */
    private fun sameShortcut(a: ShortcutInfo, b: ShortcutInfo) = a.id == b.id ||
        (a.isDynamic != b.isDynamic && a.activity == b.activity &&
            a.shortLabel?.toString() == b.shortLabel?.toString() && a.longLabel?.toString() == b.longLabel?.toString())

    fun startShortcut(ctx: Context, si: ShortcutInfo, v: View?) {
        try {
            val b = v?.let { android.app.ActivityOptions.makeScaleUpAnimation(it, 0, 0, it.width, it.height).toBundle() }
            launcherApps(ctx).startShortcut(si, v?.let { rectOf(it) }, b)
        } catch (_: Exception) {
        }
    }

    fun shortcutIcon(ctx: Context, si: ShortcutInfo): Drawable? = try {
        launcherApps(ctx).getShortcutIconDrawable(si, 0)
    } catch (_: Exception) {
        null
    }

    fun userByKey(ctx: Context, serial: Long): UserHandle =
        (ctx.getSystemService(Context.USER_SERVICE) as UserManager).getUserForSerialNumber(serial) ?: Process.myUserHandle()

    /** The profile with this number, or null when it is gone. Unlike [userByKey] it never stands in the owner's own. */
    fun exactUser(ctx: Context, serial: Long): UserHandle? = (ctx.getSystemService(Context.USER_SERVICE) as UserManager).getUserForSerialNumber(serial)

    fun serialOfMe(ctx: Context): Long =
        (ctx.getSystemService(Context.USER_SERVICE) as UserManager).getSerialNumberForUser(Process.myUserHandle())
}

/**
 * Renders launcher icons. Themed icons use the app's monochrome layer when it has one; for apps that
 * ship none, a monochrome glyph is generated from the icon itself so every icon matches.
 * Safe to call from any thread: finished icons are kept as bitmaps in a concurrent cache.
 */
object IconCache {
    private val cache = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread(r, "icon-loader").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 }
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var res: android.content.res.Resources? = null
    @Volatile private var gen = 0
    @Volatile private var preloadToken = 0
    const val SIZE = 168
    private const val LAYER = 216
    /** Overrides for themed icon colours (used on dark wallpapers); null = Material You colours. */
    @Volatile var bgOverride: Int? = null
    @Volatile var fgOverride: Int? = null

    fun clear() { gen++; preloadToken++; cache.clear() }

    /** Draws one app's icon again. Returns true when it looks different from the one we had. */
    fun refresh(ctx: Context, e: AppEntry, pal: Pal, themed: Boolean): Boolean {
        res = ctx.resources
        val k = key(e, themed)
        val b = try { build(ctx, e, pal, themed) } catch (_: Throwable) { return false }
        val old = cache[k]
        if (old != null && old.sameAs(b)) return false
        forget(e.key)
        cache[k] = b
        return true
    }

    fun forget(appKey: String) { cache.keys.removeAll { it.substringBeforeLast('#') == appKey } }

    /** The finished bitmap, or null if it has not been drawn yet. */
    fun bitmap(e: AppEntry, themed: Boolean): Bitmap? = cache[key(e, themed)]

    private fun key(e: AppEntry, themed: Boolean): String {
        val bg = bgOverride
        return e.key + (if (themed) (if (bg != null) "#d" else "#t") else "#o")
    }

    /** Ready icon from the cache, or null if it has not been drawn yet. Never does any drawing. */
    fun peek(e: AppEntry, pal: Pal, themed: Boolean): Drawable? {
        val r = res ?: return null
        val b = cache[key(e, themed)] ?: return null
        return BitmapDrawable(r, b)
    }

    fun forApp(ctx: Context, e: AppEntry, pal: Pal, themed: Boolean): Drawable {
        res = ctx.resources
        val k = key(e, themed)
        val b = cache[k] ?: build(ctx, e, pal, themed).also { cache[k] = it }
        return BitmapDrawable(ctx.resources, b)
    }

    /** Draws the icon on a worker thread and delivers it on the main thread. */
    fun loadAsync(ctx: Context, e: AppEntry, pal: Pal, themed: Boolean, done: (Drawable) -> Unit) {
        val app = ctx.applicationContext
        res = app.resources
        val g = gen
        val k = key(e, themed)
        pool.execute {
            val b = cache[k] ?: try { build(app, e, pal, themed) } catch (_: Throwable) { return@execute }
            if (g == gen) cache[k] = b
            main.post { done(BitmapDrawable(app.resources, b)) }
        }
    }

    /** Fills the cache for every app in the background so the drawer never draws while scrolling. */
    fun preload(ctx: Context, apps: List<AppEntry>, pal: Pal, themed: Boolean) {
        val app = ctx.applicationContext
        res = app.resources
        val g = gen
        val token = ++preloadToken
        val list = ArrayList(apps)
        pool.execute {
            for (e in list) {
                if (token != preloadToken || g != gen) return@execute
                val k = key(e, themed)
                if (cache.containsKey(k)) continue
                try { cache[k] = build(app, e, pal, themed) } catch (_: Throwable) {}
            }
        }
    }

    private fun build(ctx: Context, e: AppEntry, pal: Pal, themed: Boolean): Bitmap =
        (Icons.custom(ctx, e) { rawIcon(ctx, e) ?: e.info.getIcon(0) }?.let { plain(it) } ?: render(ctx, rawIcon(ctx, e) ?: e.info.getIcon(0), pal, Icons.themed(e, themed), e.own)).let { if (e.work) Profiles.badged(it, "work") else if (e.twin) Profiles.badged(it, "copy") else it }

    /** A picture from an icon pack, just as it is. */
    private fun plain(d: Drawable): Bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).also { d.setBounds(0, 0, SIZE, SIZE); d.draw(Canvas(it)) }

    /** One UI hands back an already-themed bitmap; the app's own icon keeps its layers for us to work from. */
    private fun rawIcon(ctx: Context, e: AppEntry): Drawable? = try {
        val ai = e.info.activityInfo
        val r = ctx.packageManager.getResourcesForApplication(ai.applicationInfo)
        val id = if (ai.icon != 0) ai.icon else ai.applicationInfo.icon
        if (id == 0) null else r.getDrawableForDensity(id, 640, null)
    } catch (_: Exception) { null }

    fun forDrawable(ctx: Context, src: Drawable?, pal: Pal, themed: Boolean): Drawable? {
        src ?: return null
        return BitmapDrawable(ctx.resources, render(ctx, src, pal, themed))
    }

    private fun render(ctx: Context, src: Drawable, pal: Pal, themed: Boolean, label: String? = null): Bitmap {
        var d: Drawable = src
        if (themed) {
            val glyph: Drawable? = try { makeGlyph(ctx, src, label) } catch (_: Throwable) { null }
            if (glyph != null) {
                glyph.setTint(fgOverride ?: pal.onPrimaryContainer)
                d = AdaptiveIconDrawable(ColorDrawable(bgOverride ?: pal.primaryContainer), glyph)
            }
        }
        val bmp = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, SIZE, SIZE)
        d.draw(c)
        return if ((d !is AdaptiveIconDrawable || square) && squareCorners(bmp)) rounded(bmp) else bmp
    }

    /** Some phones, such as Honor's, say icons are plain squares and round them later in their own launcher. */
    private val square by lazy {
        val b = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        AdaptiveIconDrawable(ColorDrawable(-1), null).apply { setBounds(0, 0, SIZE, SIZE) }.draw(Canvas(b))
        squareCorners(b)
    }

    /** Old-style icons that fill their whole square, corners included. */
    private fun squareCorners(b: Bitmap): Boolean {
        val a = SIZE / 25
        val z = SIZE - 1 - a
        return intArrayOf(b.getPixel(a, a), b.getPixel(z, a), b.getPixel(a, z), b.getPixel(z, z)).all { (it ushr 24) > 200 }
    }

    /** Cuts a square icon to the same shape as every other icon on the phone. */
    private fun rounded(b: Bitmap): Bitmap {
        val shape = if (square) android.graphics.Path().apply { val r = SIZE * 0.31f; addRoundRect(0f, 0f, SIZE.toFloat(), SIZE.toFloat(), r, r, android.graphics.Path.Direction.CW) }
            else AdaptiveIconDrawable(ColorDrawable(0), null).apply { setBounds(0, 0, SIZE, SIZE) }.iconMask
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(out).drawPath(shape, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.BitmapShader(b, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP)
        })
        return out
    }

    // ---- themed glyphs: one crisp colour, taken from the icon's own layers ----

    /** Share of the layer a glyph may cover: less than MIN_FILL is empty or faint, more than MAX_FILL is a solid blob. */
    private const val MIN_FILL = 0.02f
    private const val MAX_FILL = 0.30f

    /**
     * White-on-transparent glyph, sized as an adaptive-icon layer. Order of preference: the app's own monochrome
     * layer; a glyph cut out of the foreground layer; the app's first letter when neither is usable.
     */
    private fun makeGlyph(ctx: Context, src: Drawable, label: String?): Drawable? {
        val l = LAYER
        var mask: FloatArray? = null
        if (src is AdaptiveIconDrawable) {
            val mono = src.monochrome
            if (mono != null) {
                val d = mono.constantState?.newDrawable()?.mutate() ?: mono
                val m = FloatArray(l * l)
                val px = layerPixels(d, l, 0, l)
                for (i in m.indices) m[i] = (px[i] ushr 24) / 255f
                if (fillOf(m) in 0.012f..0.45f && !isBlob(m, l)) return maskDrawable(ctx, m, l)
            }
            val fg = src.foreground
            if (fg != null) mask = glyphMask(layerPixels(fg, l, 0, l), l, averageColor(src.background))
        } else {
            val inner = (l * 0.62f).toInt()
            mask = glyphMask(layerPixels(src, l, (l - inner) / 2, inner), l, null)
        }
        if (mask != null) return maskDrawable(ctx, fit(mask, l), l)
        return letterGlyph(ctx, label, l)
    }

    private fun layerPixels(d: Drawable, l: Int, off: Int, size: Int): IntArray {
        val bmp = Bitmap.createBitmap(l, l, Bitmap.Config.ARGB_8888)
        d.setBounds(off, off, off + size, off + size)
        d.draw(Canvas(bmp))
        val px = IntArray(l * l)
        bmp.getPixels(px, 0, l, 0, 0, l, l)
        return px
    }

    private fun maskDrawable(ctx: Context, m: FloatArray, l: Int): Drawable {
        val px = IntArray(l * l) { (((m[it] * 255f).toInt().coerceIn(0, 255)) shl 24) or 0xFFFFFF }
        return BitmapDrawable(ctx.resources, Bitmap.createBitmap(px, l, l, Bitmap.Config.ARGB_8888))
    }

    private fun fillOf(m: FloatArray): Float {
        var n = 0
        for (v in m) if (v > 0.5f) n++
        return n.toFloat() / m.size
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Cuts a glyph out of a foreground layer; null when nothing readable can be found. */
    private fun glyphMask(px: IntArray, l: Int, bgRef: Int?): FloatArray? {
        val n = l * l
        val a = FloatArray(n) { (px[it] ushr 24) / 255f }
        var x0 = l; var y0 = l; var x1 = -1; var y1 = -1; var cnt = 0; var solidPx = 0
        for (y in 0 until l) for (x in 0 until l) {
            val v = a[y * l + x]
            if (v > 0.5f) { cnt++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y }
            if (v > 0.78f) solidPx++
        }
        if (cnt == 0) return null
        val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
        val fullBleed = solidPx > n * 0.9f
        // a filled tile (circle / rounded square) with the real logo painted inside it
        val tile = fullBleed || (cnt.toFloat() / (bw * bh) > 0.72f && maxOf(bw, bh) > l * 0.4f)

        val gens = ArrayList<() -> FloatArray?>()
        if (!tile) {
            val m = FloatArray(n) { smooth(0.2f, 0.6f, a[it]) }
            if (fillOf(m) in MIN_FILL..MAX_FILL && !isBlob(m, l)) return m
        }
        if (fullBleed) { // only the middle of a full layer is ever seen
            val lo = l / 6; val hi = l - l / 6
            for (i in a.indices) if (i % l < lo || i % l >= hi || i / l < lo || i / l >= hi) a[i] = 0f
        }
        gens.add {
            val ref = dominantOf(px, a) ?: bgRef
            if (ref == null) null else FloatArray(n) {
                if (a[it] <= 0.05f) 0f else a[it] * smooth(0.10f, 0.22f, colorDistance(px[it], ref))
            }
        }
        gens.add { minorityByLuma(px, a, l) }
        for (g in gens) {
            val m = g() ?: continue
            if (fillOf(m) !in MIN_FILL..MAX_FILL || isBlob(m, l)) continue
            val cut = tidy(clear(m), a, l) ?: return null
            // a small object on its own background (a folder, a book) whose cut kept only a detail or two:
            // show the whole object with the details left out of it
            if (!fullBleed && maxOf(bw, bh) < l * 0.6f && fillOf(cut) < 0.045f) {
                val whole = FloatArray(n) { a[it] * (1f - cut[it]) }
                if (fillOf(whole) in MIN_FILL..MAX_FILL) return whole
            }
            return cut
        }
        return null
    }

    /** The most common opaque colour (what a tile is painted with); null if no colour clearly dominates. */
    private fun dominantOf(px: IntArray, a: FloatArray): Int? {
        val count = IntArray(4096); val sr = LongArray(4096); val sg = LongArray(4096); val sb = LongArray(4096)
        var total = 0
        for (i in px.indices) {
            if (a[i] < 0.78f) continue
            val p = px[i]
            val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
            val k = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
            count[k]++; sr[k] += r.toLong(); sg[k] += g.toLong(); sb[k] += b.toLong(); total++
        }
        if (total == 0) return null
        var best = 0
        for (i in count.indices) if (count[i] > count[best]) best = i
        if (count[best] < total * 0.25f) return null
        val c = count[best]
        return (0xFF shl 24) or ((sr[best] / c).toInt() shl 16) or ((sg[best] / c).toInt() shl 8) or (sb[best] / c).toInt()
    }

    /** Splits the opaque pixels into light and dark (Otsu) and keeps the smaller group; null if the two are too alike. */
    private fun minorityByLuma(px: IntArray, a: FloatArray, l: Int): FloatArray? {
        val hist = IntArray(256)
        val lum = IntArray(px.size)
        var total = 0
        for (i in px.indices) {
            val p = px[i]
            lum[i] = (0.299f * ((p shr 16) and 0xFF) + 0.587f * ((p shr 8) and 0xFF) + 0.114f * (p and 0xFF)).toInt().coerceIn(0, 255)
            if (a[i] > 0.5f) { hist[lum[i]]++; total++ }
        }
        if (total == 0) return null
        var sumAll = 0L
        for (i in 0..255) sumAll += i.toLong() * hist[i]
        var wB = 0; var sumB = 0L; var bestVar = -1.0; var thr = 0
        for (t in 0..255) {
            wB += hist[t]; if (wB == 0) continue
            val wF = total - wB; if (wF == 0) break
            sumB += t.toLong() * hist[t]
            val mB = sumB.toDouble() / wB; val mF = (sumAll - sumB).toDouble() / wF
            val v = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (v > bestVar) { bestVar = v; thr = t }
        }
        var nDark = 0; var sD = 0L; var sL = 0L
        for (i in px.indices) if (a[i] > 0.5f) { if (lum[i] <= thr) { nDark++; sD += lum[i] } else sL += lum[i] }
        val nLight = total - nDark
        if (nDark == 0 || nLight == 0) return null
        if (Math.abs(sD.toDouble() / nDark - sL.toDouble() / nLight) < 28.0) return null // too faint to tell apart
        val glyphDark = nDark < nLight
        val m = FloatArray(px.size) { if (a[it] > 0.5f && ((lum[it] <= thr) == glyphDark)) 1f else 0f }
        return blur(m, l)
    }

    private fun blur(m: FloatArray, l: Int): FloatArray {
        val o = FloatArray(m.size)
        for (y in 1 until l - 1) for (x in 1 until l - 1) {
            var s = 0f
            for (dy in -1..1) for (dx in -1..1) s += m[(y + dy) * l + x + dx]
            o[y * l + x] = s / 9f
        }
        return o
    }

    /**
     * Tidies a mask that was cut out of a painted picture ([a] is what the picture covers). Leftovers that only hug the
     * picture's edge (frame lines, rounded corners, slivers) are wiped. Null when the rest is too intricate to read as
     * one small glyph, such as a photo or a drawn scene: a letter is clearer then.
     */
    private fun tidy(src: FloatArray, a: FloatArray, l: Int, wipe: Boolean = true): FloatArray? {
        val m = src.copyOf()
        val inside = shaved(a, l)
        val seen = BooleanArray(m.size)
        val queue = IntArray(m.size)
        var area = 0; var edge = 0; var wiped = 0
        var x0 = l; var y0 = l; var x1 = -1; var y1 = -1
        for (start in m.indices) {
            if (m[start] <= 0.5f || seen[start]) continue
            var head = 0; var tail = 0; var rim = 0; var deep = 0
            var a0 = l; var b0 = l; var a1 = -1; var b1 = -1
            queue[tail++] = start; seen[start] = true
            while (head < tail) {
                val i = queue[head++]
                val x = i % l; val y = i / l
                if (x < a0) a0 = x; if (x > a1) a1 = x; if (y < b0) b0 = y; if (y > b1) b1 = y
                if (inside[i]) deep++
                var open = false
                for (k in 0..3) {
                    val nx = x + DX[k]; val ny = y + DY[k]
                    if (nx < 0 || ny < 0 || nx >= l || ny >= l) { open = true; continue }
                    val j = ny * l + nx
                    if (m[j] <= 0.5f) { open = true; continue }
                    if (!seen[j]) { seen[j] = true; queue[tail++] = j }
                }
                if (open) rim++
            }
            if (wipe && deep < tail * 0.12f) {
                for (q in 0 until tail) {
                    val x = queue[q] % l; val y = queue[q] / l
                    for (dy in -2..2) for (dx in -2..2) {
                        val nx = x + dx; val ny = y + dy
                        if (nx in 0 until l && ny in 0 until l) m[ny * l + nx] = 0f
                    }
                }
                wiped += tail
                continue
            }
            area += tail; edge += rim
            if (a0 < x0) x0 = a0; if (a1 > x1) x1 = a1; if (b0 < y0) y0 = b0; if (b1 > y1) y1 = b1
        }
        // an outline drawing (the Snapchat ghost) is all edge: that is the glyph itself, not a leftover
        if (wiped > area) return tidy(src, a, l, false)
        val fill = area.toFloat() / m.size
        if (fill < 0.02f) return null
        // how much outline there is to take in: for the space it spans, and for the ink it has
        val detail = edge.toFloat() / maxOf(x1 - x0 + 1, y1 - y0 + 1)
        val busy = edge / Math.sqrt(area.toDouble())
        // busy and solid, or busy with bits of a picture's edge in it: a photo, not a glyph
        val letter = (fill > 0.08f && (detail > 12.5f || busy > 18.5)) || (wiped > 0 && busy > 21.0)
        return if (letter) null else m
    }

    /** Drops the half-lit haze that a colour halfway between glyph and background leaves behind, when there is a lot of it. */
    private fun clear(m: FloatArray): FloatArray {
        var haze = 0; var ink = 0
        for (v in m) if (v > 0.6f) ink++ else if (v > 0.15f) haze++
        if (haze < ink * 0.4f) return m
        val sharp = FloatArray(m.size) { smooth(0.55f, 0.75f, m[it]) }
        return if (fillOf(sharp) >= MIN_FILL) sharp else m
    }

    /** Where the picture still is after shaving 7% off its outline. */
    private fun shaved(a: FloatArray, l: Int): BooleanArray {
        var x0 = l; var x1 = -1
        for (i in a.indices) if (a[i] > 0.5f) { val x = i % l; if (x < x0) x0 = x; if (x > x1) x1 = x }
        val r = ((x1 - x0 + 1) * 0.07f).toInt().coerceAtLeast(2)
        val row = BooleanArray(a.size)
        for (y in 0 until l) {
            var run = 0
            for (x in 0 until l) {
                run = if (a[y * l + x] > 0.5f) run + 1 else 0
                if (run >= 2 * r + 1) row[y * l + x - r] = true
            }
        }
        val out = BooleanArray(a.size)
        for (x in 0 until l) {
            var run = 0
            for (y in 0 until l) {
                run = if (row[y * l + x]) run + 1 else 0
                if (run >= 2 * r + 1) out[(y - r) * l + x] = true
            }
        }
        return out
    }

    private val DX = intArrayOf(1, -1, 0, 0)
    private val DY = intArrayOf(0, 0, 1, -1)

    /** Centres the glyph on the layer and keeps its size readable: not tiny, and inside the visible area. */
    private fun fit(m: FloatArray, l: Int): FloatArray {
        var x0 = l; var y0 = l; var x1 = -1; var y1 = -1
        for (y in 0 until l) for (x in 0 until l) if (m[y * l + x] > 0.5f) {
            if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        if (x1 < 0) return m
        val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
        val md = maxOf(bw, bh).toFloat()
        var s = 1f
        if (md < l * 0.34f) s = minOf(l * 0.40f / md, 2.4f) else if (md > l * 0.54f) s = l * 0.54f / md
        val px = IntArray(l * l) { (((m[it] * 255f).toInt().coerceIn(0, 255)) shl 24) or 0xFFFFFF }
        val src = Bitmap.createBitmap(px, l, l, Bitmap.Config.ARGB_8888)
        val out = Bitmap.createBitmap(l, l, Bitmap.Config.ARGB_8888)
        val mat = android.graphics.Matrix()
        mat.postTranslate(l / 2f - (x0 + x1 + 1) / 2f, l / 2f - (y0 + y1 + 1) / 2f)
        mat.postScale(s, s, l / 2f, l / 2f)
        Canvas(out).drawBitmap(src, mat, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        val o = IntArray(l * l)
        out.getPixels(o, 0, l, 0, 0, l, l)
        return FloatArray(l * l) { (o[it] ushr 24) / 255f }
    }

    /** The app's first letter or digit, drawn as a bold glyph in the same single colour. */
    private fun letterGlyph(ctx: Context, label: String?, l: Int): Drawable? {
        val ch = label?.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() ?: return null
        val bmp = Bitmap.createBitmap(l, l, Bitmap.Config.ARGB_8888)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            textSize = l * 0.58f
            textAlign = android.graphics.Paint.Align.CENTER
        }
        val s = ch.toString()
        val r = Rect()
        p.getTextBounds(s, 0, 1, r)
        Canvas(bmp).drawText(s, l / 2f, l / 2f - r.exactCenterY(), p)
        return BitmapDrawable(ctx.resources, bmp)
    }

    private fun averageColor(d: Drawable?): Int? {
        d ?: return null
        val s = 8
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, s, s)
        d.draw(Canvas(b))
        var r = 0L; var g = 0L; var bl = 0L; var a = 0L
        for (y in 0 until s) for (x in 0 until s) {
            val p = b.getPixel(x, y)
            val pa = p ushr 24
            a += pa; r += ((p shr 16) and 0xFF) * pa; g += ((p shr 8) and 0xFF) * pa; bl += (p and 0xFF) * pa
        }
        if (a < 255L * s * s / 2) return null
        return (0xFF shl 24) or ((r / a).toInt() shl 16) or ((g / a).toInt() shl 8) or (bl / a).toInt()
    }

    private fun colorDistance(p: Int, q: Int): Float {
        val dr = ((p shr 16) and 0xFF) - ((q shr 16) and 0xFF)
        val dg = ((p shr 8) and 0xFF) - ((q shr 8) and 0xFF)
        val db = (p and 0xFF) - (q and 0xFF)
        return Math.sqrt((dr * dr + dg * dg + db * db).toDouble()).toFloat() / 441.67f
    }
}

/** True when the mask is one solid shape (a plain square or circle): it survives shaving 8% off every side. */
private fun isBlob(m: FloatArray, l: Int): Boolean {
    var x0 = l; var y0 = l; var x1 = -1; var y1 = -1; var cnt = 0
    for (y in 0 until l) for (x in 0 until l) if (m[y * l + x] > 0.5f) {
        cnt++; if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
    }
    if (cnt == 0) return false
    val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
    val r = (maxOf(bw, bh) * 0.08f).toInt().coerceAtLeast(2)
    if (minOf(bw, bh) < 4 * r) return false
    val w = l + 1
    val s = IntArray(w * w)
    for (y in 0 until l) { var row = 0; for (x in 0 until l) {
        if (m[y * l + x] > 0.5f) row++
        s[(y + 1) * w + x + 1] = s[y * w + x + 1] + row
    } }
    var kept = 0
    val side = 2 * r + 1
    for (y in r until l - r) for (x in r until l - r) {
        val sum = s[(y + r + 1) * w + x + r + 1] - s[(y - r) * w + x + r + 1] - s[(y + r + 1) * w + x - r] + s[(y - r) * w + x - r]
        if (sum == side * side) kept++
    }
    return kept >= cnt * 0.5f
}
