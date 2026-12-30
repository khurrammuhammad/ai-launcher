package app.tiffin.launcher

import android.os.Parcelable
import kotlin.math.abs

/** What waits in the box for one chat, or for the page before a chat. Files that are still being read find their way back to it. */
class Draft(var text: String = "", files: List<Doc> = emptyList()) {
    var at = text.length
    val docs = ArrayList(files)
    /** How many files are still being read. */
    var opening = 0
    val empty get() = text.isBlank() && docs.isEmpty() && opening == 0
}

/** Where in a chat somebody was reading: a question, and how far below its top. */
class Spot(val turn: Int, val off: Int)

/** The list of chats as it was left. */
class ChatsAt(val q: String, val list: Parcelable?)

/**
 * Where the user is in Ask AI, and what they left on the way. It is held here and not by the page, because folded and
 * unfolded can be two pages. None of it is written down. Main thread only.
 */
object AskPlace {
    /** The chat on the page. Null before a chat. */
    var talk: Talk? = null
    /** The chats that Back goes through first: the ones a branch was opened from. */
    val trail = ArrayList<Talk>()
    /** The chat that was left last. */
    var last: Talk? = null
    val spots = HashMap<String, Spot>()
    var chats: ChatsAt? = null
    private val drafts = HashMap<String, Draft>()

    fun draft(t: Talk?) = drafts.getOrPut(t?.id ?: "") { Draft() }
    fun put(t: Talk?, d: Draft) { drafts[t?.id ?: ""] = d }

    /** A chat is gone for good. */
    fun forget(t: Talk) { trail.remove(t); if (last === t) last = null }
    /** Every chat is gone. What was typed before a chat stays. */
    fun forgetAll() {
        val d = draft(null)
        listOfNotNull(talk, last).forEach { Runs.stop(it) }
        talk = null; last = null; trail.clear(); spots.clear(); drafts.clear(); chats = null
        put(null, d)
    }
}

/** What one Back does on the Ask AI page. */
enum class BackStep {
    /** The page or what lies over it is already on its way out. */
    WAIT, KEYBOARD, OVERLAY, EDIT, LOADING, PARENT, START, LEAVE;

    companion object {
        fun of(leaving: Boolean, keyboard: Boolean, overlay: Boolean, editing: Boolean, loading: Boolean, parent: Boolean, chat: Boolean) = when {
            leaving -> WAIT
            keyboard -> KEYBOARD
            overlay -> OVERLAY
            editing -> EDIT
            loading -> LOADING
            chat && parent -> PARENT
            chat -> START
            else -> LEAVE
        }
    }
}

/** Tells a pull upwards from a tap, a sideways swipe and a change of mind. [need] is far enough, or [little] with a flick. */
class UpPull(private val slop: Float, private val need: Float, private val little: Float, private val flick: Float) {
    private var x = 0f
    private var y = 0f
    private var watching = false
    var pulling = false
        private set
    /** How far up the finger is. */
    var by = 0f
        private set
    val far get() = by >= need
    val on get() = watching || pulling

    fun down(x: Float, y: Float) { this.x = x; this.y = y; by = 0f; watching = true; pulling = false }

    /** True once this is a pull. The first clear direction decides, and stays decided. */
    fun move(x: Float, y: Float): Boolean {
        val up = this.y - y; val across = abs(x - this.x)
        if (watching && (up > slop || across > slop || -up > slop)) { watching = false; pulling = up > slop && up >= 1.5f * across }
        if (pulling) by = maxOf(0f, up)
        return pulling
    }

    /** The finger is lifted at [vy] pixels a second. True when that opens what was pulled. */
    fun up(vy: Float): Boolean { val yes = pulling && vy < flick && (far || by >= little && vy < -flick); drop(); return yes }
    fun drop() { watching = false; pulling = false; by = 0f }
}
