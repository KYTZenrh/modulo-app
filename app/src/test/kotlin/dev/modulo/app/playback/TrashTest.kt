package dev.modulo.app.playback

import dev.modulo.app.core.obj
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrashTest {
    private fun t(id: String, artist: String?, title: String = "Song $id", artistId: String? = null) = obj("id" to id, "title" to title, "artist" to artist, "artistId" to artistId)
    private val trash = Trash(obj(
        "songs" to obj("s1" to obj("title" to "Hello", "artist" to "Adele"), "s2" to obj("title" to "Untitled", "artist" to "")),
        "artists" to obj("id:x" to obj("name" to "Tyler, The Creator", "artistId" to "https://www.youtube.com/channel/UCx"), "name:band" to obj("name" to "Band", "artistId" to null))))

    @Test fun blocksSongAndItsOtherUploads() {
        assertTrue(trash.has(t("s1", "Adele", "Hello")))
        assertTrue(trash.has(t("v", "AdeleVEVO", "Hello (Official Video)")))
        assertFalse(trash.has(t("n", "Adele", "Skyfall")))
        assertFalse(trash.has(t("u", null, "Untitled")))
    }

    @Test fun blocksArtistByIdNameAndCollaboration() {
        assertTrue(trash.has(t("a", "Tyler", artistId = "UCx")))
        assertTrue(trash.has(t("b", "Tyler, The Creator")))
        assertTrue(trash.has(t("c", "Someone & Band")))
        assertFalse(trash.has(t("d", "Bandana", artistId = "UCy")))
        assertFalse(trash.has(t("e", null)))
    }

    @Test fun emptyBlocksNothing() = assertFalse(Trash(null).has(t("s1", "Adele")))
}
