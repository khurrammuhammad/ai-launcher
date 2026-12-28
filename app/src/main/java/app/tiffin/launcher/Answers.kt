package app.tiffin.launcher

import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.PasswordTransformationMethod
import android.text.style.LeadingMarginSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import android.util.Base64
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.http.StreamResponse
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.helpers.BetaMessageAccumulator
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaAssistantMessageParam
import com.anthropic.models.beta.messages.BetaContentBlock
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaRawMessageStreamEvent
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaUserMessageParam
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318
import com.anthropic.models.beta.messages.MessageCreateParams
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The user's own API key. It is encrypted with a key that never leaves this phone's Keystore, so a copy of the settings is no use. */
object ApiKey {
    const val PREF = "aiKey"
    private const val ALIAS = "tiffin-ai"

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    fun isSet(store: Store) = store.sp.contains(PREF)

    fun save(store: Store, key: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        store.sp.edit().putString(PREF, Base64.encodeToString(c.iv + c.doFinal(key.toByteArray()), Base64.NO_WRAP)).apply()
    }

    fun read(store: Store): String? = try {
        val b = Base64.decode(store.sp.getString(PREF, null)!!, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, b, 0, 12)) }
        String(c.doFinal(b, 12, b.size - 12))
    } catch (_: Exception) { null }

    fun clear(store: Store) { store.sp.edit().remove(PREF).apply() }
}

class AiModel(val id: String, val name: String)

val AI_MODELS = listOf(AiModel("claude-opus-5-6", "Opus 5.6"), AiModel("claude-sonnet-5-6", "Sonnet 5.6"), AiModel("claude-haiku-5-5", "Haiku 5.5"))
var Store.aiModel: String
    get() = sp.getString("aiModel", null)?.takeIf { m -> AI_MODELS.any { it.id == m } } ?: AI_MODELS[0].id
    set(v) = sp.edit().putString("aiModel", v).apply()
/** Whether Claude may see the names of the apps on this phone when it makes something. Off until the user says so, and never copied to another phone. */
var Store.aiApps: Boolean
    get() = sp.getBoolean("aiApps", false)
    set(v) = sp.edit().putBoolean("aiApps", v).apply()
var Store.aiWeb: Boolean
    get() = sp.getBoolean("aiWeb", false)
    set(v) = sp.edit().putBoolean("aiWeb", v).apply()

/** One conversation with Claude, held in memory only. Everything here is called on the main thread; the network has its own. */
class Chat(private val store: Store) {
    interface Watcher {
        /** The answer so far. */
        fun onText(s: String)
        /** The end: [note] says what went wrong or was left out, or is null. */
        fun onEnd(s: String, note: String?)
    }

    companion object {
        private const val SYSTEM = "You are answering inside a phone launcher, in a small card. Lead with the answer and keep it short unless the user asks for depth. " +
            "Use plain paragraphs, short lists, bold and code blocks. Don't use tables, images or LaTeX, because the card can't show them."
        private const val MAX_TURNS = 5

        fun client(key: String): AnthropicClient = AnthropicOkHttpClient.builder().apiKey(key).build()

        /** What to tell the user about a failure. Never includes the key or the prompt. */
        fun explain(e: Throwable): String = when (e) {
            is UnauthorizedException -> "Your API key wasn't accepted. Check it in Launcher settings › Answers"
            is PermissionDeniedException -> "Your API key isn't allowed to use this model"
            is NotFoundException -> "This model isn't available to your API key. Choose another in Launcher settings › Answers"
            is RateLimitException -> "Too many requests, or your limit is used up. Try again in a moment"
            is AnthropicServiceException -> when {
                e.message.orEmpty().contains("credit balance") -> "Your API account is out of credit"
                e.statusCode() == 402 -> "Your API account has a billing problem"
                e.statusCode() >= 500 || e.type().orElse(null)?.toString() == "overloaded_error" -> "Claude is busy right now. Try again in a moment"
                else -> "Claude couldn't answer that (error ${e.statusCode()})"
            }
            is AnthropicIoException, is java.io.IOException -> "No connection to Claude. Check your internet"
            else -> "Something went wrong. Try again"
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    /** Only ever added to, or cut back to before a question that got no answer: Claude checks that its own turns come back unchanged. */
    private var history = listOf<BetaMessageParam>()
    /** The model and tools a chat began with. They stay for all of it, because Claude refuses a chat whose set-up changed half way. */
    private var setup: Pair<String, Boolean>? = null
    private var client: Pair<String, AnthropicClient>? = null
    private var run = 0
    @Volatile private var open: StreamResponse<*>? = null
    var busy = false
        private set
    val started get() = history.isNotEmpty() || busy

    fun reset() { stop(); history = emptyList() }

    /** Stops an answer that is being written. What came so far stays on screen, but is not part of the conversation. */
    fun stop() {
        run++
        busy = false
        val o = open ?: return
        open = null
        Thread { try { o.close() } catch (_: Exception) {} }.start()
    }

    fun ask(question: String, w: Watcher) {
        stop()
        val key = ApiKey.read(store)
        if (key == null) { w.onEnd("", "Add your API key again in Launcher settings › Answers"); return }
        val me = run
        busy = true
        if (history.isEmpty()) setup = store.aiModel to store.aiWeb
        val (model, web) = setup!!
        val from = history + BetaMessageParam.ofUser(BetaUserMessageParam.builder().content(question).build())
        val api = client?.takeIf { it.first == key }?.second ?: client(key).also { client = key to it }
        Thread {
            val text = StringBuilder()
            var turns = from
            var note: String? = null
            var keep = false
            var shown = 0L
            try {
                for (n in 1..MAX_TURNS) {
                    if (run != me) return@Thread
                    val got = BetaMessageAccumulator.create()
                    api.beta().messages().createStreaming(params(model, web, turns)).use { s: StreamResponse<BetaRawMessageStreamEvent> ->
                        if (run != me) return@Thread
                        open = s
                        s.stream().forEach { e ->
                            got.accumulate(e)
                            e.contentBlockDelta().flatMap { it.delta().text() }.ifPresent { d -> text.append(d.text()) }
                            val now = System.nanoTime() / 1_000_000
                            if (now - shown > 60 && text.isNotEmpty()) { shown = now; val t = text.toString(); ui.post { if (run == me) w.onText(t) } }
                        }
                    }
                    val m = got.message()
                    val why = m.stopReason().orElse(null)
                    if (why == BetaStopReason.REFUSAL) { note = "Claude declined to answer this"; keep = false; break }
                    turns = turns + echo(m)
                    keep = true
                    if (why == BetaStopReason.PAUSE_TURN) { if (n == MAX_TURNS) note = "The search took too long, so this answer isn't finished"; continue }
                    if (why == BetaStopReason.MAX_TOKENS) note = "This answer was cut off because it got too long"
                    if (why == BetaStopReason.MODEL_CONTEXT_WINDOW_EXCEEDED) note = "This chat is full. Start a new one"
                    break
                }
            } catch (e: Throwable) {
                if (e is OutOfMemoryError) throw e
                keep = false
                note = explain(e)
            }
            val end = turns
            ui.post {
                if (run != me) return@post
                open = null
                busy = false
                if (keep) history = end
                w.onEnd(text.toString().trim(), note ?: if (text.isBlank()) "Claude sent an empty answer. Try again" else null)
            }
        }.start()
    }

    private fun params(model: String, web: Boolean, turns: List<BetaMessageParam>): MessageCreateParams {
        val b = MessageCreateParams.builder().model(model).maxTokens(64_000L).system(SYSTEM).messages(turns)
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.MEDIUM).build())
        // When a safety check stops a harmless question, another Claude model gets to answer it. Haiku has no such option.
        if (!model.contains("haiku")) b.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
        if (web) b.addTool(BetaWebSearchTool20260318.builder().maxUses(5L).build())
        return b.build()
    }

    /** Claude's turn, as it goes back with the next question. */
    private fun echo(m: BetaMessage): BetaMessageParam {
        val blocks = m.content()
        val cut = blocks.indexOfLast { it.isFallback() }
        if (cut < 0) return m.toParam()
        // Another model took over half way. What the first one was thinking, and searches it didn't finish, stay out.
        fun unfinished(i: Int): Boolean = blocks[i].isServerToolUse() && !(i + 1 < cut && answersTool(blocks[i + 1]))
        val kept = blocks.filterIndexed { i, b -> i >= cut || !(b.isThinking() || b.isRedactedThinking() || b.isToolUse() || unfinished(i)) }
        return BetaMessageParam.ofAssistant(BetaAssistantMessageParam.builder().contentOfContentBlockParams(kept.map { it.toParam() }).build())
    }

    private fun answersTool(b: BetaContentBlock) = b.isWebSearchToolResult() || b.isCodeExecutionToolResult() || b.isBashCodeExecutionToolResult()
}

/** The bits of Markdown that answers use: headings, bold, lists and code. */
object Marks {
    private val bold = Regex("\\*\\*(.+?)\\*\\*|`([^`\\n]+)`")

    fun of(ctx: Context, s: String): CharSequence {
        val out = SpannableStringBuilder()
        var code = false
        fun span(from: Int, vararg w: Any) = w.forEach { out.setSpan(it, from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        for (line in s.lines()) {
            if (line.trimStart().startsWith("```")) { code = !code; continue }
            if (out.isNotEmpty()) out.append('\n')
            val at = out.length
            if (code) { out.append(line); span(at, TypefaceSpan("monospace"), RelativeSizeSpan(0.88f)); continue }
            val head = Regex("^#{1,6}\\s+").find(line)
            val dot = Regex("^(\\s*)[-*]\\s+").find(line)
            val num = Regex("^\\s*\\d+[.)]\\s+").find(line)
            inline(out, if (head != null) line.substring(head.range.last + 1) else if (dot != null) "•  " + line.substring(dot.range.last + 1) else line)
            if (head != null) span(at, StyleSpan(Typeface.BOLD), RelativeSizeSpan(1.1f))
            if (dot != null || num != null) span(at, LeadingMarginSpan.Standard(ctx.dpi(4 + 6 * (dot?.groupValues?.get(1)?.length ?: 0).coerceAtMost(6)), ctx.dpi(18)))
        }
        return out
    }

    private fun inline(out: SpannableStringBuilder, s: String) {
        var i = 0
        for (m in bold.findAll(s)) {
            out.append(s, i, m.range.first)
            val at = out.length
            val b = m.groupValues[1]
            out.append(b.ifEmpty { m.groupValues[2] })
            out.setSpan(if (b.isNotEmpty()) StyleSpan(Typeface.BOLD) else TypefaceSpan("monospace"), at, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i = m.range.last + 1
        }
        out.append(s, i, s.length)
    }
}

/** Launcher settings › Answers: the key, the model and web search. */
class AnswersActivity : PageActivity() {
    private var checking = false
    private var status: String? = null

    override fun title() = "Answers"

    override fun onCreate(b: android.os.Bundle?) {
        super.onCreate(b)
        // The key is typed here, so this page stays out of screenshots and the recent apps list.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }

    override fun fill(col: LinearLayout) {
        val on = ApiKey.isSet(store)
        note(col, "With your own Claude API key, answers appear on the Ask AI page. Anthropic bills your API account for what you use. A Claude app subscription is separate.")
        card(col, "API key") {
            link(if (on) "Replace the key" else "Add your key", if (checking) "Checking…" else status ?: if (on) "Saved, encrypted on this phone" else "Starts with sk-ant-") { enter() }
            link("Get a key", "platform.claude.com") { Ask.open(this@AnswersActivity, android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://platform.claude.com/settings/keys"))) }
            if (on) link("Remove the key", "Remove", false) { ApiKey.clear(store); status = null; build() }
        }
        card(col, "Answers") {
            choice("Model", AI_MODELS.map { it.name }, AI_MODELS.indexOfFirst { it.id == store.aiModel }) { store.aiModel = AI_MODELS[it].id }
            toggle("Search the web", "Claude looks things up when it helps. Searches cost extra", store.aiWeb) { store.aiWeb = it }
            toggle("Share app names when creating", "So Claude can put your apps in folders on the Create with Tiffin page. Work apps are left out", store.aiApps) { store.aiApps = it }
        }
        note(col, "A change here applies from your next new chat. Opus is the most capable of these, and Haiku the cheapest. Your question and the chat it belongs to go to Anthropic when you ask. The chat isn't saved on this phone, but your last five prompts are, under Recent.")
    }

    private fun enter() {
        // Password managers would otherwise offer to keep the key, whatever the field asks for
        val field = object : EditText(this) { override fun getAutofillType() = AUTOFILL_TYPE_NONE }.apply {
            hint = "sk-ant-…"; setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            transformationMethod = PasswordTransformationMethod.getInstance()
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
            imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val box = LinearLayout(this).apply { setPadding(dpi(24), dpi(8), dpi(24), 0); addView(field, LinearLayout.LayoutParams(-1, -2)) }
        val d = com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle("Your Claude API key").setView(box)
            .setPositiveButton("Save") { _, _ ->
                getSystemService(android.view.autofill.AutofillManager::class.java)?.cancel()
                val k = field.text.toString().trim()
                if (k.isEmpty()) return@setPositiveButton
                if (k.any { it.isWhitespace() || it.code !in 33..126 }) { status = "That doesn't look like a key"; build(); return@setPositiveButton }
                check(k)
            }.setNegativeButton("Cancel", null).create()
        d.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        d.window?.decorView?.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        d.show()
    }

    /** Looks the model up with the new key, which costs nothing. A key that is refused is not saved. */
    private fun check(k: String) {
        checking = true; build()
        val model = store.aiModel
        Thread {
            val err = try { Chat.client(k).models().retrieve(model); null } catch (e: Exception) { e }
            runOnUiThread {
                checking = false
                if (err !is UnauthorizedException) ApiKey.save(store, k)
                status = when (err) { null -> "Works. Saved, encrypted on this phone"; is UnauthorizedException -> "This key wasn't accepted, so it isn't saved"; else -> "Saved, but not checked: ${Chat.explain(err)}" }
                if (!isDestroyed) build()
            }
        }.start()
    }
}
