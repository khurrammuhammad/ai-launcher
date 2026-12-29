package app.tiffin.launcher

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.helpers.BetaMessageAccumulator
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaAssistantMessageParam
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaContentBlock
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaRequestDocumentBlock
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaThinkingConfigAdaptive
import com.anthropic.models.beta.messages.BetaUserMessageParam
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318
import com.anthropic.models.beta.messages.MessageCreateParams
import com.anthropic.models.models.ModelListParams
import java.util.concurrent.ConcurrentHashMap

/** Talks to Claude through Anthropic's own library. The other services are in [Wires]. Call it off the main thread. */
object Claude {
    private const val MAX_TURNS = 5
    private var kept: Pair<String, AnthropicClient>? = null
    /** What a model turned down before, so it isn't sent again. Older ones don't take everything. */
    private val without = ConcurrentHashMap<String, Set<String>>()

    @Synchronized private fun client(key: String): AnthropicClient = kept?.takeIf { it.first == key }?.second ?: AnthropicOkHttpClient.builder().apiKey(key).build().also { kept = key to it }

    fun models(key: String): List<LiveModel> = try {
        client(key).models().list(ModelListParams.builder().limit(1000L).build()).autoPager().map { m ->
            val can = m.capabilities().orElse(null)
            LiveModel(Service.CLAUDE, m.id(), m.displayName(), m.createdAt().toEpochSecond(), can?.imageInput()?.supported(), can?.pdfInput()?.supported(), m.maxInputTokens().orElse(0L), m.maxTokens().orElse(0L))
        }.sortedByDescending { it.made }
    } catch (e: Exception) { throw plain(e) }

    /** Asks, and returns once the answer is complete. With a [form] the answer is JSON that keeps to that schema. The result says what is missing, or is null. */
    fun ask(a: Asking, ear: Ear, line: Line, form: Map<String, Any>? = null): String? {
        var turns = a.turns.map { said(it) }
        val api = client(a.key)
        var note: String? = null
        var any = false
        var n = 0
        while (n < MAX_TURNS) {
            if (line.cut) return null
            val got = BetaMessageAccumulator.create()
            val off = without[a.model] ?: emptySet()
            if (a.web && "web" in off) note = "This model can't search the web, so it answered from memory"
            try {
                api.beta().messages().createStreaming(params(a, turns, form, off)).use { s ->
                    line.hold { s.close() }
                    s.stream().forEach { e ->
                        got.accumulate(e)
                        e.contentBlockStart().ifPresent { b -> val c = b.contentBlock(); if (c.isServerToolUse()) ear.doing("Searching the web") else if (c.isThinking()) ear.doing("Thinking") }
                        e.contentBlockDelta().ifPresent { d ->
                            d.delta().text().ifPresent { any = true; ear.text(it.text()) }
                            d.delta().citations().flatMap { it.citation().webSearchResultLocation() }.ifPresent { ear.source(Source(it.title().orElse(""), it.url())) }
                        }
                    }
                }
            } catch (e: Exception) {
                if (line.cut) return null
                val refused = if (any || e !is AnthropicServiceException || e.statusCode() != 400) null else turnedDown(e.message.orEmpty().lowercase()).firstOrNull { it !in off }
                if (refused == null) throw plain(e)
                without[a.model] = off + refused
                continue
            }
            n++
            val m = got.message()
            m.usage().let { u -> ear.spent(Spent(u.inputTokens(), u.cacheReadInputTokens().orElse(0L), u.cacheCreationInputTokens().orElse(0L), u.outputTokens(), u.serverToolUse().map { it.webSearchRequests().toInt() }.orElse(0), null, m.model().asString())) }
            val why = m.stopReason().orElse(null)
            if (why == BetaStopReason.REFUSAL) return "Claude declined to answer this"
            if (why == BetaStopReason.PAUSE_TURN) { if (n == MAX_TURNS) return "The search took too long, so this answer isn't finished"; turns = turns + echo(m); continue }
            if (why == BetaStopReason.MAX_TOKENS) return "This answer was cut off because it got too long"
            if (why == BetaStopReason.MODEL_CONTEXT_WINDOW_EXCEEDED) return "This chat is too long for this model. Start a new one, or choose a model with more room"
            if (form != null && why != BetaStopReason.END_TURN) return "Claude's answer didn't fit"
            break
        }
        return note
    }

    private fun turnedDown(m: String) = listOf("effort" to "effort", "fallback" to "fallback", "web_search" to "web", "tool" to "web", "thinking" to "thinking").filter { m.contains(it.first) }.map { it.second }

    private fun params(a: Asking, turns: List<BetaMessageParam>, form: Map<String, Any>?, off: Set<String>): MessageCreateParams {
        val b = MessageCreateParams.builder().model(a.model).maxTokens(if (a.out > 0) minOf(a.out, 64_000L) else 64_000L).messages(turns)
        if (a.system.isNotEmpty()) b.system(a.system)
        val o = BetaOutputConfig.builder()
        if ("effort" !in off) o.effort(if (form != null || a.quick) BetaOutputConfig.Effort.LOW else BetaOutputConfig.Effort.MEDIUM)
        if (form != null) o.format(BetaJsonOutputFormat.builder().schema(BetaJsonOutputFormat.Schema.builder().putAllAdditionalProperties(form.mapValues { JsonValue.from(it.value) }).build()).build())
        if ("effort" !in off || form != null) b.outputConfig(o.build())
        if ("thinking" !in off) b.thinking(BetaThinkingConfigAdaptive.builder().build())
        // When a safety check stops a harmless question, another Claude model gets to answer it. Haiku has no such option.
        if ("fallback" !in off && !a.model.contains("haiku")) b.fallbacksDefault().addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
        if (a.web && "web" !in off) b.addTool(BetaWebSearchTool20260318.builder().maxUses(5L).build())
        return b.build()
    }

    private fun said(t: Said): BetaMessageParam {
        if (!t.mine) return BetaMessageParam.ofAssistant(BetaAssistantMessageParam.builder().content(t.text).build())
        return BetaMessageParam.ofUser(BetaUserMessageParam.builder().contentOfContentBlockParams(t.pieces.map { p -> when (p.kind) {
            Piece.Kind.TEXT -> BetaContentBlockParam.ofText(p.text)
            Piece.Kind.IMAGE -> BetaContentBlockParam.ofImage(BetaBase64ImageSource.builder().data(p.data).mediaType(BetaBase64ImageSource.MediaType.of(p.mime)).build())
            Piece.Kind.PDF -> BetaContentBlockParam.ofDocument(BetaRequestDocumentBlock.builder().base64Source(p.data).title(p.name).build())
            Piece.Kind.AUDIO -> throw AiError("Claude can't listen to recordings")
        } }).build())
    }

    /** Claude's turn while it is still searching, as it goes back to be finished. */
    private fun echo(m: BetaMessage): BetaMessageParam {
        val blocks = m.content()
        val cut = blocks.indexOfLast { it.isFallback() }
        if (cut < 0) return m.toParam()
        // Another model took over half way. What the first one was thinking, and searches it didn't finish, stay out.
        fun unfinished(i: Int): Boolean = blocks[i].isServerToolUse() && !(i + 1 < cut && answersTool(blocks[i + 1]))
        val left = blocks.filterIndexed { i, b -> i >= cut || !(b.isThinking() || b.isRedactedThinking() || b.isToolUse() || unfinished(i)) }
        return BetaMessageParam.ofAssistant(BetaAssistantMessageParam.builder().contentOfContentBlockParams(left.map { it.toParam() }).build())
    }

    private fun answersTool(b: BetaContentBlock) = b.isWebSearchToolResult() || b.isCodeExecutionToolResult() || b.isBashCodeExecutionToolResult()

    /** A failure in words for the user. Never includes the key or the question. */
    private fun plain(e: Exception): Exception = when (e) {
        is AiError -> e
        is UnauthorizedException -> AiError("Your Claude key wasn't accepted. Check it in Ask AI settings", 401)
        is PermissionDeniedException -> AiError("Your Claude key isn't allowed to use this model", 403)
        is NotFoundException -> AiError("This model isn't available to your Claude key. Choose another", 404)
        is RateLimitException -> AiError("Too many requests to Claude, or your limit is used up. Try again in a moment", 429)
        is AnthropicServiceException -> AiError(when {
            e.message.orEmpty().contains("credit balance") -> "Your Claude API account is out of credit"
            e.statusCode() == 402 -> "Your Claude API account has a billing problem"
            e.statusCode() >= 500 || e.type().orElse(null)?.toString() == "overloaded_error" -> "Claude is busy right now. Try again in a moment"
            e.message.orEmpty().contains("too long") -> "This chat is too long for this model. Start a new one, or choose a model with more room"
            else -> "Claude couldn't answer that (error ${e.statusCode()})"
        }, e.statusCode())
        is AnthropicIoException -> java.io.IOException(e.javaClass.simpleName)
        else -> e
    }
}
