package app.tiffin.launcher

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Takes in pictures and files for a question, and turns them into what each model can read. Call it off the main thread. */
object Attach {
    private const val MAX_FILE = 20_000_000
    private const val MAX_WORDS = 300_000
    private const val SIDE = 1568

    /** Copies what was chosen into AI Launcher's own storage, made smaller where that helps. */
    fun take(ctx: Context, uri: Uri): Doc {
        val r = ctx.contentResolver
        val name = nameOf(r, uri)
        val type = r.getType(uri) ?: ""
        val id = java.util.UUID.randomUUID().toString().take(18)
        val dir = Talks.files(ctx)
        try {
            if (type.startsWith("image/") && !type.contains("svg")) {
                val b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(r, uri)) { d, i, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val k = SIDE.toFloat() / maxOf(i.size.width, i.size.height)
                    if (k < 1) d.setTargetSize(maxOf(1, (i.size.width * k).toInt()), maxOf(1, (i.size.height * k).toInt()))
                }
                File(dir, "$id.jpg").outputStream().use { jpeg(b, it) }
                return Doc(Piece.Kind.IMAGE, name, "$id.jpg")
            }
            val bytes = (r.openInputStream(uri) ?: throw AiError("Couldn't open $name")).use { read(it, MAX_FILE) } ?: throw AiError("$name is too big. Files can be up to 20 MB")
            if (type == "application/pdf" || name.endsWith(".pdf", true)) { File(dir, "$id.pdf").writeBytes(bytes); return Doc(Piece.Kind.PDF, name, "$id.pdf") }
            val words = (if (bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) office(bytes) else words(bytes)) ?: throw AiError("AI Launcher can't read $name. Pictures, PDFs, Office files and text work")
            if (words.isBlank()) throw AiError("There are no words in $name")
            File(dir, "$id.txt").writeText(words.take(MAX_WORDS))
            return Doc(Piece.Kind.TEXT, name, "$id.txt", if (words.length > MAX_WORDS) "Only the first part fits" else "")
        } catch (e: AiError) { throw e } catch (_: Exception) { throw AiError("Couldn't open $name") }
    }

    private fun nameOf(r: ContentResolver, uri: Uri): String = try {
        r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: Exception) { null }?.take(80) ?: "File"

    private fun read(i: InputStream, max: Int): ByteArray? {
        val o = ByteArrayOutputStream(); val b = ByteArray(65_536)
        while (true) { val n = i.read(b); if (n < 0) return o.toByteArray(); if (o.size() + n > max) return null; o.write(b, 0, n) }
    }

    private fun jpeg(b: Bitmap, o: java.io.OutputStream) {
        // JPEG has no see-through, so that becomes white.
        val flat = if (b.hasAlpha()) Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(b, 0f, 0f, null) } } else b
        flat.compress(Bitmap.CompressFormat.JPEG, 86, o)
    }

    /** Plain text in any of the usual encodings, or null when it isn't text. */
    fun words(b: ByteArray): String? {
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte()) return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        if (b.take(8_000).any { it == 0.toByte() }) return null
        val s = String(b, Charsets.UTF_8)
        // Older files aren't UTF-8. Those are Western European more often than not.
        return (if (s.take(20_000).count { it == '\uFFFD' } > 2) String(b, Charsets.ISO_8859_1) else s).removePrefix("\uFEFF")
    }

    /** The words in a Word, PowerPoint or Excel file, or null for any other zip. */
    fun office(b: ByteArray): String? {
        val parts = HashMap<String, String>()
        ZipInputStream(b.inputStream()).use { z ->
            var room = 40_000_000
            while (true) {
                val e = z.nextEntry ?: break
                if (!Regex("word/document\\.xml|ppt/slides/slide\\d+\\.xml|xl/sharedStrings\\.xml|xl/worksheets/sheet\\d+\\.xml").matches(e.name)) continue
                val x = read(z, room) ?: throw AiError("That file is too big")
                room -= x.size; parts[e.name] = String(x, Charsets.UTF_8)
            }
        }
        fun plain(x: String) = x.replace(Regex("<[^>]+>"), "").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        fun number(s: String) = Regex("\\d+").findAll(s).last().value.toInt()
        parts["word/document.xml"]?.let { x -> return plain(x.replace(Regex("<w:tab/>|</w:tc>"), "\t").replace(Regex("</w:p>|<w:br/>"), "\n")).replace(Regex("\n{3,}"), "\n\n").trim() }
        val slides = parts.filterKeys { it.startsWith("ppt/") }
        if (slides.isNotEmpty()) return slides.entries.sortedBy { number(it.key) }.joinToString("\n\n") { "Slide ${number(it.key)}\n" + plain(it.value.replace("</a:p>", "\n")).trim() }
        val sheets = parts.filterKeys { it.startsWith("xl/worksheets/") }
        if (sheets.isEmpty()) return null
        val shared = parts["xl/sharedStrings.xml"]?.let { x -> Regex("<si>(.*?)</si>|<si/>", RegexOption.DOT_MATCHES_ALL).findAll(x).map { plain(it.groupValues[1]) }.toList() } ?: emptyList()
        val cell = Regex("<c([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL)
        return sheets.entries.sortedBy { number(it.key) }.joinToString("\n\n") { (k, x) ->
            "Sheet ${number(k)}\n" + Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(x).joinToString("\n") { r ->
                cell.findAll(r.groupValues[1]).joinToString("\t") { c ->
                    val v = Regex("<v>(.*?)</v>", RegexOption.DOT_MATCHES_ALL).find(c.groupValues[2])?.groupValues?.get(1)
                    if (c.groupValues[1].contains("t=\"s\"")) shared.getOrNull(v?.toIntOrNull() ?: -1) ?: "" else plain(v ?: c.groupValues[2])
                }
            }
        }
    }

    // ---- on the way to a model

    /** Services that read a PDF as it is. The others get its words, or pictures of its pages. */
    private val readers = setOf(Service.CLAUDE, Service.OPENAI, Service.GEMINI, Service.META, Service.PERPLEXITY, Service.OPENROUTER)

    /** [d] in a form that [s] and its model [m] take. What couldn't go along is told in [left]. */
    fun pieces(ctx: Context, d: Doc, s: Service, m: LiveModel?, left: MutableSet<String>): List<Piece> {
        val f = File(Talks.files(ctx), d.file)
        if (!f.exists()) { left.add("${d.name} isn't on this phone any more"); return emptyList() }
        val sees = s != Service.TYPINGMIND && m?.sees != false
        return when (d.kind) {
            Piece.Kind.TEXT -> listOf(wrap(d.name, f.readText()))
            Piece.Kind.IMAGE -> if (sees) listOf(Piece(d.kind, mime = "image/jpeg", data = b64(f.readBytes()), name = d.name)) else { left.add("This model can't see pictures, so it only got the words"); emptyList() }
            Piece.Kind.PDF -> if (s in readers && m?.reads != false) listOf(Piece(d.kind, data = b64(f.readBytes()), name = d.name)) else pages(d, f, sees, if (s == Service.CURSOR) 5 else 10, left)
            Piece.Kind.AUDIO -> emptyList() // Only dictation has those
        }
    }

    private fun wrap(name: String, words: String) = Piece(Piece.Kind.TEXT, "The file \"$name\":\n\n$words\n\n(End of \"$name\")")
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    private fun pages(d: Doc, f: File, sees: Boolean, most: Int, left: MutableSet<String>): List<Piece> = try {
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd -> PdfRenderer(fd).use { p ->
            val words = if (Build.VERSION.SDK_INT >= 35) (0 until minOf(p.pageCount, 200)).joinToString("\n\n") { i -> p.openPage(i).use { g -> g.textContents.joinToString("\n") { it.text } } }.trim() else ""
            if (words.length > 40 * minOf(p.pageCount, 200)) return listOf(wrap(d.name, words.take(MAX_WORDS)))
            if (!sees) { left.add("This model can't read ${d.name}"); return emptyList() }
            if (p.pageCount > most) left.add("Only the first $most pages of ${d.name} went along")
            (0 until minOf(p.pageCount, most)).map { i -> p.openPage(i).use { g ->
                val k = SIDE.toFloat() / maxOf(g.width, g.height)
                val b = Bitmap.createBitmap(maxOf(1, (g.width * k).toInt()), maxOf(1, (g.height * k).toInt()), Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
                g.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                Piece(Piece.Kind.IMAGE, mime = "image/jpeg", data = b64(ByteArrayOutputStream().also { jpeg(b, it) }.toByteArray()), name = d.name).also { b.recycle() }
            } }
        } }
    } catch (_: Exception) { left.add("${d.name} couldn't be opened"); emptyList() }
}
