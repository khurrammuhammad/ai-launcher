package app.tiffin.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/**
 * The values a watch has seen, as a thin line, with the value that is waited for as a dashed one. It only draws what was really seen:
 * where nobody looked for a long time, the line is broken. [full] adds the highest and lowest value, days, and a finger can follow it.
 */
@SuppressLint("ViewConstructor")
class WatchChart(ctx: Context, private val look: Look, private val points: List<Pair<Long, Double>>, private val aim: Double?, private val full: Boolean, private val show: (Double) -> String) : View(ctx) {
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(2f); strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = if (look.light) look.text else ACCENT }
    private val area = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dp(1f); color = withAlpha(look.text, 0x99); pathEffect = DashPathEffect(floatArrayOf(ctx.dp(4f), ctx.dp(4f)), 0f) }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * resources.displayMetrics.scaledDensity; color = look.muted; typeface = Fonts.sans }
    private val path = Path(); private val under = Path()
    private var x = FloatArray(0); private var y = FloatArray(0); private var aimY = -1f
    private val top = if (full) ctx.dp(22f) else ctx.dp(4f); private val low = if (full) ctx.dp(22f) else ctx.dp(4f)
    private var at = -1
    private val lo: Double; private val hi: Double
    init {
        val v = points.map { it.second } + listOfNotNull(aim)
        val a = v.minOrNull() ?: 0.0; val b = v.maxOrNull() ?: 1.0; val room = if (b - a < 1e-9) maxOf(abs(a) * 0.02, 1.0) else 0.0
        lo = a - room; hi = b + room
        contentDescription = if (points.isEmpty()) "No history yet" else "Chart of ${points.size} values, from ${show(points.minOf { it.second })} to ${show(points.maxOf { it.second })}, now ${show(points.last().second)}" + (aim?.let { ", waiting for ${show(it)}" } ?: "")
    }

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) {
        val pad = context.dp(5f); val n = points.size
        path.reset(); under.reset(); x = FloatArray(n); y = FloatArray(n)
        fun py(v: Double) = (top + (hi - v) / (hi - lo) * (h - top - low)).toFloat()
        aimY = aim?.let { py(it) } ?: -1f
        if (n == 0) return
        val a = points[0].first; val b = points[n - 1].first
        var from = 0
        for (i in 0 until n) {
            x[i] = if (b == a) w - pad else pad + (w - 2 * pad) * ((points[i].first - a).toDouble() / (b - a)).toFloat(); y[i] = py(points[i].second)
            val gap = i > 0 && points[i].first - points[i - 1].first > GAP
            if (i == 0 || gap) { if (gap) close(from, i - 1, h); from = i; path.moveTo(x[i], y[i]); if (i + 1 >= n || points[i + 1].first - points[i].first > GAP) path.lineTo(x[i] + 0.1f, y[i]) } else path.lineTo(x[i], y[i])
        }
        close(from, n - 1, h)
        area.shader = LinearGradient(0f, top, 0f, h - low, withAlpha(line.color, 0x3D), withAlpha(line.color, 0), Shader.TileMode.CLAMP)
    }
    private fun close(a: Int, b: Int, h: Int) { if (b <= a) return; under.moveTo(x[a], h - low); for (i in a..b) under.lineTo(x[i], y[i]); under.lineTo(x[b], h - low); under.close() }

    override fun onDraw(c: Canvas) {
        val n = points.size; val w = width.toFloat()
        if (aimY >= 0) { c.drawLine(0f, aimY, w, aimY, dash); if (full) { val s = show(aim!!); val tw = words.measureText(s); c.drawText(s, w - tw - context.dp(2f), if (aimY < height / 2) aimY - context.dp(5f) else aimY + words.textSize + context.dp(2f), words.apply { color = look.sub }) } }
        if (n == 0) return
        c.drawPath(under, area); c.drawPath(path, line)
        val i = if (at in 0 until n) at else n - 1
        if (at >= 0) c.drawLine(x[i], top, x[i], height - low, dash)
        dot.color = if (look.light) 0x33000000 else 0x33FFFFFF; c.drawCircle(x[i], y[i], context.dp(if (full) 7f else 5f), dot); dot.color = line.color; c.drawCircle(x[i], y[i], context.dp(if (full) 4f else 3f), dot)
        if (!full) return
        words.color = look.muted
        val base = height - context.dp(5f)
        if (at >= 0) { val s = show(points[i].second) + "  ·  " + day(points[i].first, true); val tw = words.measureText(s); words.color = look.text; c.drawText(s, (x[i] - tw / 2).coerceIn(0f, maxOf(0f, w - tw)), words.textSize + context.dp(1f), words) }
        else if (n > 1) {
            val a = points.indices.maxByOrNull { points[it].second }!!; val b = points.indices.minByOrNull { points[it].second }!!
            if (points[a].second > points[b].second) { val s = "Highest ${show(points[a].second)}"; c.drawText(s, 0f, words.textSize + context.dp(1f), words); val r = "Lowest ${show(points[b].second)}"; c.drawText(r, w - words.measureText(r), words.textSize + context.dp(1f), words) }
        }
        if (n > 1) { c.drawText(day(points[0].first, false), 0f, base, words); val s = day(points[n - 1].first, false); c.drawText(s, w - words.measureText(s), base, words) }
    }
    private fun day(t: Long, time: Boolean) = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).let { it.format(DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())) + if (time) ", " + WatchWords.clock(t, it.zone) else "" }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!full || points.size < 2) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> { parent?.requestDisallowInterceptTouchEvent(e.actionMasked == MotionEvent.ACTION_MOVE); val i = x.indices.minByOrNull { abs(x[it] - e.x) } ?: return true; if (i != at) { at = i; performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK); invalidate() } }
            else -> { at = -1; invalidate() }
        }
        return true
    }

    companion object {
        /** Longer than this without a value, and nobody knows what was in between. */
        private const val GAP = 3 * 86_400_000L
        /** The value a rule waits for, if there is one that can be drawn. */
        fun aim(w: Watch, s: WatchState): Double? { val f = WatchSource.of(w.kind).chart ?: return null; val t = w.rule?.tests()?.firstOrNull { it.field == f } ?: return null
            return when (t.op) { Op.CHANGE, Op.IN, Op.OUT -> null; Op.UP -> s.first[f]?.let { it * (1 + t.a / 100) }.takeIf { w.rule is Rule.Test }; Op.DOWN -> s.first[f]?.let { it * (1 - t.a / 100) }.takeIf { w.rule is Rule.Test }; else -> t.a } }
    }
}
