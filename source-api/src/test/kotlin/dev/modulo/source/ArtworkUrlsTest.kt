package dev.modulo.source

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkUrlsTest {
    private fun both(url: String) = ArtworkUrls.list(url) to ArtworkUrls.large(url)

    // ---- Google image CDNs ----
    @Test fun ytMusicAlbumArtWh() {
        val u = "https://lh3.googleusercontent.com/2Cp1EP4mxlKWa_N1Tu4Fv5BsO0kAQ6Zf6BAv9QjYzIDZY4pTuG0aY0dNtZ0w=w60-h60-l90-rj"
        assertEquals("https://lh3.googleusercontent.com/2Cp1EP4mxlKWa_N1Tu4Fv5BsO0kAQ6Zf6BAv9QjYzIDZY4pTuG0aY0dNtZ0w=w544-h544-l90-rj" to
            "https://lh3.googleusercontent.com/2Cp1EP4mxlKWa_N1Tu4Fv5BsO0kAQ6Zf6BAv9QjYzIDZY4pTuG0aY0dNtZ0w=w1200-h1200-l90-rj", both(u))
    }

    @Test fun smartCropTokensAreKept() {
        val u = "https://lh3.googleusercontent.com/AbC-dEf_123=w120-h120-p-l90-rj-mo"
        assertEquals("https://lh3.googleusercontent.com/AbC-dEf_123=w1200-h1200-p-l90-rj-mo", ArtworkUrls.large(u))
        assertEquals("https://lh3.googleusercontent.com/AbC-dEf_123=w544-h544-p-l90-rj-mo", ArtworkUrls.list(u))
    }

    @Test fun avatarSizeParam() {
        val u = "https://yt3.ggpht.com/ytc/AIdro_kX4gU8qD9mR1lL0v3Zl_7m=s88-c-k-c0x00ffffff-no-rj"
        assertEquals("https://yt3.ggpht.com/ytc/AIdro_kX4gU8qD9mR1lL0v3Zl_7m=s544-c-k-c0x00ffffff-no-rj" to
            "https://yt3.ggpht.com/ytc/AIdro_kX4gU8qD9mR1lL0v3Zl_7m=s1200-c-k-c0x00ffffff-no-rj", both(u))
    }

    @Test fun otherGoogleSubdomains() {
        assertEquals("https://yt4.ggpht.com/abc=s1200-c-k", ArtworkUrls.large("https://yt4.ggpht.com/abc=s176-c-k"))
        assertEquals("https://lh5.googleusercontent.com/x/y=w1200-h1200", ArtworkUrls.large("https://lh5.googleusercontent.com/x/y=w226-h226"))
        assertEquals("https://yt3.googleusercontent.com/z=s1200", ArtworkUrls.large("//yt3.googleusercontent.com/z=s900"))
    }

    @Test fun nonSquareKeepsAspect() {
        assertEquals("https://lh3.googleusercontent.com/v=w1200-h675-l90-rj", ArtworkUrls.large("https://lh3.googleusercontent.com/v=w544-h306-l90-rj"))
    }

    @Test fun queryIsKept() {
        assertEquals("https://lh3.googleusercontent.com/a=w544-h544?x=1", ArtworkUrls.list("https://lh3.googleusercontent.com/a=w60-h60?x=1"))
    }

    @Test fun googleWithoutParamsUnchanged() {
        val u = "https://lh3.googleusercontent.com/some/path/image"
        assertEquals(u to u, both(u))
    }

    // ---- i.ytimg.com ----
    @Test fun ytimgVariants() {
        val id = "kJQP7kiw5Fk"
        val expected = "https://i.ytimg.com/vi/$id/mqdefault.jpg" to "https://i.ytimg.com/vi/$id/maxresdefault.jpg"
        assertEquals(expected, both("https://i.ytimg.com/vi/$id/hqdefault.jpg"))
        assertEquals(expected, both("https://i.ytimg.com/vi/$id/hq720.jpg?sqp=-oaymwEcCNAFEJQDSFXyq4qpAw4IARUAAIhCGAFwAcABBg==&rs=AOn4CLC"))
        assertEquals(expected, both("https://i.ytimg.com/vi_webp/$id/sddefault.webp"))
        assertEquals(expected, both("https://i9.ytimg.com/vi/$id/default.jpg"))
        assertEquals(expected, both("http://i.ytimg.com/vi/$id/maxresdefault.jpg"))
    }

    @Test fun ytimgOtherPathsUnchanged() {
        val u = "https://i.ytimg.com/an_webp/kJQP7kiw5Fk/mqdefault_6s.webp?du=3000"
        assertEquals(u to u, both(u))
    }

    // ---- unknown ----
    @Test fun unknownHostsUnchanged() {
        for (u in listOf("https://example.com/a=w60-h60", "https://evil.googleusercontent.com.example.org/a=s88", "https://cdn.example/x.jpg"))
            assertEquals(u to u, both(u))
        assertNull(ArtworkUrls.list(null)); assertNull(ArtworkUrls.large(null))
    }
}
