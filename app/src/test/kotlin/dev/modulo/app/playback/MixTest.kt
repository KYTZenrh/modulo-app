package dev.modulo.app.playback

import dev.modulo.app.core.get
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MixTest {
    private fun t(id: String, artist: String, title: String = "Song $id", at: Long = 0) = obj("id" to id, "title" to title, "artist" to artist, "playedAt" to at)
    private val radio = (1..30).map { t("r$it", "Band$it") }
    private fun ids(l: List<kotlinx.serialization.json.JsonObject>) = l.map { it["id"].str() }

    @Test fun someFavouritesOfTheSameStyle() {
        val likes = listOf(t("f1", "Band3"), t("f2", "Band4 & Someone"), t("f3", "Band5"), t("off", "Polka Guy"))
        val out = ids(Mix.pick(t("s", "Seed"), radio, likes, emptyList(), emptyList()))
        assertEquals(10, out.size)
        assertEquals(2, out.count { it!!.startsWith("f") })   // places 3 and 7
        assertTrue("off" !in out)
        assertTrue(out[2]!!.startsWith("f") && out[6]!!.startsWith("f"))
    }

    @Test fun recentAndQueuedNeverRepeat() {
        val likes = listOf(t("f1", "Band3"), t("f2", "Band4"))
        val history = listOf(t("f1", "Band3", at = 5), t("r1", "Band1", at = 4))
        val out = ids(Mix.pick(null, radio, likes, history, listOf(t("r2", "Band2"))))
        assertTrue(listOf("f1", "r1", "r2").none { it in out })
        assertEquals(out.size, out.toSet().size)
    }

    @Test fun otherUploadOfTheSameSongCounts() {
        val out = Mix.pick(t("s", "Adele", "Hello"), listOf(t("v", "AdeleVEVO", "Hello (Official Video)"), t("n", "Adele", "Skyfall")), emptyList(), emptyList(), emptyList())
        assertEquals(listOf("n"), ids(out))
    }

    @Test fun noMatchingFavouritesGivesRadioOnly() = assertEquals(10, Mix.pick(null, radio, listOf(t("off", "Polka Guy")), emptyList(), emptyList()).size)
}
