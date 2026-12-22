package dev.modulo.app.addons

import dev.modulo.app.diag.Diagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestTest {
    private fun m(json: String) = Manifest.parse(json)
    private val ok = """{"id":"sleep-timer","name":"Sleep timer","version":"1.0.0","type":"extension","main":"index.js",
        "files":["modulo.json","index.js"],"permissions":["player:read","ui"]}"""

    @Test fun validExtension() {
        val x = m(ok)
        assertEquals("sleep-timer", x.id)
        assertEquals(listOf("player:read", "ui"), x.permissions)
    }

    @Test fun rejectsUnknownPermission() {
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("\"ui\"", "\"root\"")) }
    }

    @Test fun networkNeedsDomainsAndViceVersa() {
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("\"ui\"]", "\"ui\",\"network\"]")) }
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("\"permissions\"", "\"network\":[\"lrclib.net\"],\"permissions\"")) }
        val withNet = m(ok.replace("\"ui\"]", "\"ui\",\"network\"],\"network\":[\"LRCLIB.net\"]"))
        assertEquals(listOf("lrclib.net"), withNet.network)
    }

    @Test fun rejectsPathTraversalAndBadIds() {
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("\"index.js\"]", "\"index.js\",\"../x.js\"]")) }
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("sleep-timer", "../etc")) }
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("sleep-timer", "AB")) }
        assertThrows(IllegalArgumentException::class.java) { Manifest.checkPath("/abs.js") }
        assertThrows(IllegalArgumentException::class.java) { Manifest.checkPath("a\\b.js") }
        assertEquals("css/theme.css", Manifest.checkPath("css/theme.css"))
    }

    @Test fun mainMustBeListedAndMatchType() {
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("\"main\":\"index.js\"", "\"main\":\"other.js\"")) }
        assertThrows(IllegalArgumentException::class.java) { m(ok.replace("\"type\":\"extension\"", "\"type\":\"theme\"")) }
        assertThrows(IllegalArgumentException::class.java) { m("not json") }
    }

    @Test fun themeSchemesAreValidated() {
        val theme = """{"id":"t1x","name":"T","version":"1.0.0","type":"theme","main":"theme.css","files":["modulo.json","theme.css"],
            "schemes":{"Dark":{"--bg":"#000000","--fg":"rgb(1,2,3)"}}}"""
        m(theme)
        assertThrows(IllegalArgumentException::class.java) { m(theme.replace("#000000", "url(https://evil/x)")) }
        assertThrows(IllegalArgumentException::class.java) { m(theme.replace("#000000", "red;} body{x")) }
        assertThrows(IllegalArgumentException::class.java) { m(theme.replace("\"--bg\"", "\"bg\"")) }
        assertThrows(IllegalArgumentException::class.java) { m(theme.replace("\"schemes\"", "\"permissions\":[\"ui\"],\"schemes\"")) }
    }

    @Test fun appNeedsTitle() {
        val app = """{"id":"lyrics","name":"Lyrics","version":"1.0.0","type":"app","main":"index.html","files":["modulo.json","index.html"],"app":{"title":"Lyrics"}}"""
        m(app)
        assertThrows(IllegalArgumentException::class.java) { m(app.replace(",\"app\":{\"title\":\"Lyrics\"}", "")) }
    }

    @Test fun versionCompare() {
        assertTrue(Manifest.compareVersions("1.2.0", "1.1.9") > 0)
        assertTrue(Manifest.compareVersions("1.10.0", "1.9.0") > 0)
        assertTrue(Manifest.compareVersions("2.0.0-beta.1", "2.0.0") < 0)
        assertEquals(0, Manifest.compareVersions("1.0.0", "1.0.0"))
    }

    @Test fun diagnosticsRedaction() {
        val r = Diagnostics.redact("GET https://rr1---sn.googlevideo.com/videoplayback?expire=1&sig=SECRET failed; visitorData=CgtABC pot=XYZ")
        assertFalse(r.contains("SECRET")); assertFalse(r.contains("CgtABC")); assertFalse(r.contains("XYZ"))
        assertTrue(r.contains("rr1---sn.googlevideo.com"))
        // Strategy names that contain "pot" must survive (regression: "itx-direct-pot: UNAVAILABLE").
        assertEquals("attempts: itx-direct-pot: UNAVAILABLE; newpipe: UNAVAILABLE", Diagnostics.redact("attempts: itx-direct-pot: UNAVAILABLE; newpipe: UNAVAILABLE"))
    }
}
