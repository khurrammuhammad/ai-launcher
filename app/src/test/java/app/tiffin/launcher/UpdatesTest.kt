package app.tiffin.launcher

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdatesTest {
    private val files = "https://github.com/khurrammuhammad/ai-launcher/releases/download/"
    private val sha = "85c5920aa5483bcb6797b7399cd57e4f4b52b4e5f810c188aa60aabd245615c5"

    private fun asset(name: String, v: String, digest: String? = "sha256:$sha", from: String = files) =
        JSONObject().put("name", name).put("size", 7740354).put("browser_download_url", "${from}v$v/$name").also { if (digest != null) it.put("digest", digest) }
    private fun release(v: String, vararg a: JSONObject) = JSONObject().put("tag_name", "v$v").put("draft", false).put("prerelease", false).put("published_at", "2026-12-30T01:46:04Z").put("body", "Text").put("assets", JSONArray(a.toList()))
    private fun list(vararg r: JSONObject) = Updates.read(JSONArray(r.toList()).toString())

    @Test fun order() {
        assertTrue(Updates.compare("5.10", "5.9") > 0); assertTrue(Updates.compare("5.4", "5.4.1") < 0); assertTrue(Updates.compare("6", "5.99.9") > 0)
        assertEquals(0, Updates.compare("5.4", "5.4.0"))
        assertEquals(listOf("5.10", "5.9", "5.4.1"), list(release("5.9"), release("5.4.1"), release("5.10")).map { it.version })
    }

    @Test fun files() {
        val r = list(release("5.5", asset("AI-Launcher-5.5.apk", "5.5"), asset("AI-Launcher-5.5-full.apk", "5.5"))).single()
        assertEquals("${files}v5.5/AI-Launcher-5.5-full.apk", r.full!!.url); assertEquals("${files}v5.5/AI-Launcher-5.5.apk", r.small!!.url)
        assertEquals(sha, r.full!!.sha); assertEquals("2026-12-30", r.day)
    }

    @Test fun onlyWhatWasPublished() {
        val name = "AI-Launcher-5.5.apk"
        assertNull(list(release("5.5", asset(name, "5.5", null))).single().small)
        assertNull(list(release("5.5", asset(name, "5.5", "md5:123"))).single().small)
        assertNull(list(release("5.5", asset(name, "5.5", from = "https://example.com/"))).single().small)
        assertNull(list(release("5.5", asset(name, "5.5", from = files.replace("https", "http")))).single().small)
        assertNull(list(release("5.5", asset("other.apk", "5.5"))).single().small)
        assertNull(list(release("5.5", asset(name, "5.5").put("size", 0))).single().small)
    }

    @Test fun unfinishedVersionsAreLeftOut() {
        assertTrue(list(release("5.5").put("draft", true), release("5.6").put("prerelease", true), release("5.7-beta"), release("nightly")).isEmpty())
        assertEquals("", list(release("5.5").put("body", JSONObject.NULL)).single().notes)
        assertTrue(Updates.read("[]").isEmpty())
        assertThrows(org.json.JSONException::class.java) { Updates.read("""{"message":"rate limit"}""") }
    }

    @Test fun notes() {
        val n = Notes.of("Easier to read on **busy** wallpapers.\r\n\r\n- **Glass that adapts.** Tiles darken, see [the guide](https://x.y).\r\n- **Your choice.** Settings > `Tiles`:\r\n  Clear or Dense.\r\n- No bold here\r\n\r\n| File | For |\r\n| --- | --- |\r\n\r\nSHA-256\r\n```\r\nabc\r\n```")
        assertEquals("Easier to read on busy wallpapers.", n.intro)
        assertEquals(listOf("Glass that adapts" to "Tiles darken, see the guide.", "Your choice" to "Settings > Tiles: Clear or Dense.", "" to "No bold here"), n.points)
        assertTrue(Notes.of("").let { it.intro.isEmpty() && it.points.isEmpty() })
    }
}
