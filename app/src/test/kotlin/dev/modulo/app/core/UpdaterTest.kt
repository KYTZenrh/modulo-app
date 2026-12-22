package dev.modulo.app.core

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class UpdaterTest {
    @get:Rule val tmp = TemporaryFolder()
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"   // of "abc"
    private fun json(url: String, digest: String) =
        """{"tag_name":"v1.2.0","body":"New","assets":[{"name":"notes.txt","browser_download_url":"x"},{"name":"Modulo.apk","browser_download_url":"$url","digest":"sha256:$digest"}]}"""

    @Test fun versionsCompareAsNumbers() {
        assertTrue(Updater.newer("0.10.0", "0.9.1")); assertTrue(Updater.newer("1.0", "0.9.9")); assertTrue(Updater.newer("0.9.0.1", "0.9.0"))
        assertFalse(Updater.newer("0.9.0", "0.9.0")); assertFalse(Updater.newer("0.9.0", "0.9.1")); assertFalse(Updater.newer("1.0", "1.0.0"))
    }

    @Test fun findsAndDownloadsTheApk() = serve { s, u ->
        s.enqueue(MockResponse(body = json(s.url("/a.apk").toString(), sha))); s.enqueue(MockResponse(body = "abc"))
        val r = u.latest()!!
        assertEquals("1.2.0", r.version); assertEquals("New", r.notes)
        assertEquals("abc", u.download(r, tmp.root).readText())
    }

    @Test fun damagedDownloadIsDeleted() = serve { s, u ->
        s.enqueue(MockResponse(body = json(s.url("/a.apk").toString(), sha))); s.enqueue(MockResponse(body = "abd"))
        val r = u.latest()!!
        assertThrows(IOException::class.java) { u.download(r, tmp.root) }
        assertEquals(0, tmp.root.listFiles()!!.size)
    }

    @Test fun noReleaseYetOrNoApk() = serve { s, u ->
        s.enqueue(MockResponse(code = 404)); assertNull(u.latest())
        s.enqueue(MockResponse(body = """{"tag_name":"v1.0.0","assets":[]}""")); assertNull(u.latest())
    }

    @Test fun plainHttpIsRefused() {
        val r = Updater.Release("1.0.0", "", "http://example.com/a.apk", null)
        assertThrows(IllegalArgumentException::class.java) { Updater(OkHttpClient(), "https://x").download(r, tmp.root) }
    }

    private fun serve(block: (MockWebServer, Updater) -> Unit) {
        val s = MockWebServer(); s.start()
        try { block(s, Updater(OkHttpClient(), s.url("/latest").toString(), allowHttp = true)) } finally { s.close() }
    }
}
