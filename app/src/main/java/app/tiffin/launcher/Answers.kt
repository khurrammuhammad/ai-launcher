package app.tiffin.launcher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** Launcher settings › AI services: which services are connected, and how they are used. With a "service" extra it is the page of that one. */
class AnswersActivity : PageActivity() {
    private val one get() = intent.getStringExtra("service")?.let { Service.of(it) }
    private var checking = false
    private var status: String? = null
    private val watcher = { if (!isDestroyed) build() }

    override fun title() = one?.title ?: "AI services"

    override fun onCreate(b: android.os.Bundle?) {
        super.onCreate(b)
        // Keys are typed on a service's own page, so that stays out of screenshots and the recent apps list.
        if (one != null) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        Models.watchers.add(watcher)
        Models.refresh(this, store, 6 * 3_600_000L)
    }
    override fun onDestroy() { Models.watchers.remove(watcher); super.onDestroy() }

    override fun fill(col: LinearLayout) { val s = one; if (s == null) all(col) else service(col, s) }

    private fun about(s: Service): String {
        val n = Models.of(store, s).size
        return Models.trouble[s] ?: if (s == Service.TYPINGMIND) "$n agent${if (n == 1) "" else "s"}" else if (n == 0) (if (Models.busy(s)) "Loading models…" else "Connected") else "$n models"
    }

    private fun all(col: LinearLayout) {
        val on = Models.connected(store)
        note(col, "Connect the services you use with your own API keys. Each one bills your account there for what you ask. A subscription to an app, such as Claude Pro or ChatGPT Plus, is separate and doesn't include a key.")
        fun Card.open(s: Service, sub: String) { val r = row(s.title, sub, MarkDrawable(s)); r.background = ripple(look.press, null, rect(-1, dp(22f))); r.setOnClickListener { startActivity(Intent(this@AnswersActivity, AnswersActivity::class.java).putExtra("service", s.id)) } }
        if (on.isNotEmpty()) card(col, "Connected") { on.forEach { open(it, about(it)) } }
        card(col, if (on.isEmpty()) "Services" else "Add another") { Service.entries.filter { it !in on }.forEach { open(it, it.about) } }
        card(col, "Answers") {
            toggle("Search the web", "Models look things up when it helps. Searches can cost extra. Perplexity always searches", store.aiWeb) { store.aiWeb = it }
            if (on.isNotEmpty()) link("Create and wallpapers", store.aiMaker?.name ?: "Choose a model") { maker() }
            toggle("Share app names when creating", "So a model can put your apps in folders on the Create with Tiffin page. Work apps are left out", store.aiApps) { store.aiApps = it }
        }
        card(col, "Chats") {
            toggle("Save chats", "On this phone only. They aren't part of a backup", store.aiKeep) { store.aiKeep = it }
            link("Delete all chats", "Delete", false) {
                MaterialAlertDialogBuilder(this@AnswersActivity).setTitle("Delete all chats?").setMessage("Every saved chat and the files in it are removed from this phone. This can't be undone.")
                    .setPositiveButton("Delete") { _, _ -> Talks.deleteAll(this@AnswersActivity) }.setNegativeButton("Cancel", null).show()
            }
        }
        note(col, "What you ask goes straight from this phone to the service you ask, with the rest of that chat and its files. Tiffin has no server in between. Your keys are encrypted on this phone.")
    }

    private fun maker() {
        val rows = Models.connected(store).filter { it.wire != Wire.CURSOR && it.wire != Wire.AGENT }.flatMap { s -> Models.of(store, s).map { PickRow(it.key, Models.show(it), s.title, MarkDrawable(s)) } }
        if (rows.isEmpty()) return
        showPicker(this, pal, "Model for Create and wallpapers", rows, false) { l -> l.firstOrNull()?.let { k -> store.aiMaker = Pick(k, rows.first { it.key == k }.title); build() } }
    }

    private fun service(col: LinearLayout, s: Service) {
        val on = Models.on(store, s); val key = ApiKey.isSet(store, s)
        note(col, when (s) {
            Service.CURSOR -> "Each chat starts a Cursor agent in the cloud, without a code repository. It takes longer to begin than a chat model, and Cursor bills it as agent use."
            Service.TYPINGMIND -> "Talks to agents you made in TypingMind for Teams, which is the plan with an API. TypingMind sends each answer in one piece, so it doesn't appear word by word."
            Service.OWN -> "For a model that runs on your own computer, with Ollama, LM Studio or anything else that copies OpenAI's chat format. Without https, the address has to be in your own network."
            Service.PERPLEXITY -> "Every answer is looked up on the web and comes with its sources."
            Service.OPENROUTER -> "One key for models from nearly every maker."
            else -> "${s.about}. Models show up here the day the service adds them."
        })
        if (s == Service.OWN) card(col, "Your server") {
            link("Address", if (checking) "Checking…" else status ?: store.aiOwn.ifEmpty { "Such as 192.168.1.20:11434" }) { enter(s) }
            if (on) link("Disconnect", "Remove", false) { store.aiOwn = ""; ApiKey.clear(store, s); status = null; Models.forget(this@AnswersActivity, s) }
        } else card(col, "API key") {
            link(if (key) "Replace the key" else "Add your key", if (checking) "Checking…" else status ?: if (key) "Saved, encrypted on this phone" else "Paste it from ${host(s.keys)}") { enter(s) }
            link("Get a key", host(s.keys)) { Ask.open(this@AnswersActivity, Intent(Intent.ACTION_VIEW, Uri.parse(s.keys))) }
            if (key) link("Remove the key", "Remove", false) { ApiKey.clear(store, s); status = null; Models.forget(this@AnswersActivity, s) }
        }
        if (s == Service.TYPINGMIND) card(col, "Agents") {
            for (a in store.aiAgents) link(a.name, "Remove", false) { store.aiAgents = store.aiAgents - a; Models.tell() }
            link("Add an agent", "Its ID is in the agent's settings in TypingMind") { agent() }
            toggle("Data in Europe", "For teams whose TypingMind data is kept in the EU", store.aiEurope) { store.aiEurope = it }
        } else if (on) card(col, "Models") {
            val l = Models.of(store, s)
            link(if (l.isEmpty()) "Models" else "${l.size} models", if (Models.busy(s)) "Updating…" else Models.trouble[s] ?: "Refresh", Models.busy(s) || Models.trouble[s] != null) { Models.refresh(this@AnswersActivity, store, 0) }
        }
    }

    private fun host(u: String) = Uri.parse(u).host ?: ""

    /** A box that password managers and keyboards don't learn from. */
    private fun secret(h: String) = object : EditText(this) { override fun getAutofillType() = AUTOFILL_TYPE_NONE }.apply {
        hint = h; setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        transformationMethod = PasswordTransformationMethod.getInstance()
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    private fun ask(title: String, fields: List<EditText>, ok: () -> Unit) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dpi(24), dpi(8), dpi(24), 0); fields.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) } }
        val d = MaterialAlertDialogBuilder(this).setTitle(title).setView(box).setPositiveButton("Save") { _, _ -> getSystemService(android.view.autofill.AutofillManager::class.java)?.cancel(); ok() }.setNegativeButton("Cancel", null).create()
        d.window?.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        d.window?.decorView?.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        d.show()
    }

    private fun enter(s: Service) {
        val own = s == Service.OWN
        val at = EditText(this).apply { hint = "http://192.168.1.20:11434/v1"; setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; setText(store.aiOwn) }
        val f = secret(if (own) "API key, if it needs one" else "API key")
        ask(if (own) "Your own server" else "Your ${s.title} key", if (own) listOf(at, f) else listOf(f)) {
            val k = f.text.toString().trim()
            if (k.any { it.isWhitespace() || it.code !in 33..126 }) { status = "That doesn't look like a key"; build(); return@ask }
            val base = if (own) address(at.text.toString()) else Models.base(store, s)
            if (if (own) base.isEmpty() else k.isEmpty()) return@ask
            if (own && !Wires.allowed(base)) { status = "Use https, or an address in your own network"; build(); return@ask }
            // The saved key only goes to the address it was saved for.
            check(s, k.ifEmpty { if (own && base == store.aiOwn) ApiKey.read(store, s) ?: "" else "" }, base)
        }
    }

    /** Asks for the models with the new key, which costs nothing. A key that is refused is not saved. */
    private fun check(s: Service, k: String, base: String) {
        checking = true; build()
        Models.check(this, store, s, k, base) { err ->
            checking = false
            val refused = err is AiError && (err.code == 401 || err.message?.contains("wasn't accepted") == true)
            val saved = !refused && !(s == Service.OWN && err != null)
            if (saved) { if (s == Service.OWN) store.aiOwn = base; if (k.isEmpty()) ApiKey.clear(store, s) else ApiKey.save(store, s, k) }
            status = when {
                refused -> "This key wasn't accepted, so it isn't saved"
                err != null -> if (saved) "Saved, but not checked: ${Models.explain(s, err)}" else Models.explain(s, err)
                s == Service.OWN -> null
                s == Service.TYPINGMIND -> "Saved. Now add an agent"
                else -> "Works. Saved, encrypted on this phone"
            }
            if (saved && store.aiPicks.isEmpty()) Models.defaults(store).firstOrNull()?.let { store.aiPicks = listOf(it) }
        }
    }

    private fun agent() {
        val name = EditText(this).apply { hint = "Name"; setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val id = EditText(this).apply { hint = "Agent ID"; setSingleLine(true); inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        ask("Add an agent", listOf(name, id)) {
            val i = id.text.toString().trim(); if (i.isEmpty()) return@ask
            store.aiAgents = store.aiAgents.filter { it.id != i } + Pick("typingmind|$i", name.text.toString().trim().ifEmpty { "Agent" }); Models.tell()
        }
    }

    companion object {
        /** "192.168.1.20:11434" as a whole address. */
        fun address(typed: String): String {
            var s = typed.trim().trimEnd('/')
            if (s.isEmpty()) return ""
            if (!s.contains("://")) s = if (Wires.allowed("http://$s")) "http://$s" else "https://$s"
            return if (s.substringAfter("://").contains('/')) s else "$s/v1"
        }
    }
}
