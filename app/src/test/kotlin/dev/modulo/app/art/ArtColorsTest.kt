package dev.modulo.app.art

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtColorsTest {
    @Test fun allowsOnlyCspImageHostsOverHttps() {
        for (u in listOf("https://i.ytimg.com/vi/kJQP7kiw5Fk/maxresdefault.jpg", "https://i9.ytimg.com/vi/x/y.jpg", "https://yt3.ggpht.com/a=s88",
            "https://yt4.ggpht.com/a", "https://lh3.googleusercontent.com/a=w60-h60", "https://yt3.googleusercontent.com/b"))
            assertTrue(u, ArtColors.allowed(u))
        for (u in listOf("http://i.ytimg.com/vi/x/y.jpg", "https://example.com/a.jpg", "https://ytimg.com.evil.org/a.jpg",
            "https://evilgoogleusercontent.com/a", "file:///sdcard/a.jpg", "data:image/png;base64,AAAA", "not a url", "https://127.0.0.1/a"))
            assertFalse(u, ArtColors.allowed(u))
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsDisallowedCandidateBeforeAnyNetwork() = runTest {
        ArtColors.colors(OkHttpClient(), "https://i.ytimg.com/vi/kJQP7kiw5Fk/maxresdefault.jpg", listOf("https://example.com/x.jpg"))
    }

    @Test fun sampleSizeKeepsShortSideAtLeastTarget() {
        assertEquals(2, ArtColors.sampleSize(1280, 720, 200))
        assertEquals(4, ArtColors.sampleSize(1200, 1200, 200))
        assertEquals(1, ArtColors.sampleSize(320, 180, 200))
        assertEquals(1, ArtColors.sampleSize(60, 60, 200))
    }

    @Test fun hexAndContrast() {
        assertEquals("#ff8000", ArtColors.hex(0xFFFF8000.toInt()))
        assertEquals("#000000", ArtColors.onColor(0xFFFFFFFF.toInt()))
        assertEquals("#ffffff", ArtColors.onColor(0xFF000000.toInt()))
        assertEquals("#ffffff", ArtColors.onColor(0xFF1E3A8A.toInt()))   // dark blue
        assertEquals("#000000", ArtColors.onColor(0xFFFFD54F.toInt()))   // amber
    }
}
