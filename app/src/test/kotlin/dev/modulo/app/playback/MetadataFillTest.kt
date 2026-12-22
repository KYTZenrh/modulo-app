package dev.modulo.app.playback

import dev.modulo.app.core.get
import dev.modulo.app.core.long
import dev.modulo.app.core.obj
import dev.modulo.app.core.str
import dev.modulo.source.TrackMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MetadataFillTest {
    private val id = "kJQP7kiw5Fk"
    private val resolved = TrackMetadata("Despacito", "Luis Fonsi", 282_000)

    /** Regression: an extension called Modulo.Queue.add([{id}]) – only an id was queued. */
    @Test fun idOnlyTrackGetsTitleArtistThumbnailDuration() {
        val out = MetadataFill.fill(obj("id" to id), id, resolved)!!
        assertEquals("Despacito", out["title"].str())
        assertEquals("Luis Fonsi", out["artist"].str())
        assertEquals("https://i.ytimg.com/vi/$id/mqdefault.jpg", out["thumbnail"].str())
        assertEquals("https://i.ytimg.com/vi/$id/maxresdefault.jpg", out["artwork"].str())
        assertEquals(282_000L, out["durationMs"].long())
        assertEquals("TRACK", out["kind"].str())
    }

    /** Test tools queue {id, title=id}: the id placeholder counts as missing. */
    @Test fun titleEqualToIdIsReplaced() {
        assertEquals("Despacito", MetadataFill.fill(obj("id" to id, "title" to id), id, resolved)!!["title"].str())
    }

    @Test fun callerSuppliedValuesAreNeverOverridden() {
        val t = obj("kind" to "TRACK", "id" to id, "title" to "My title", "artist" to "My artist",
            "thumbnail" to "https://i.ytimg.com/custom.jpg", "durationMs" to 1000)
        assertNull("nothing missing -> no change", MetadataFill.fill(t, id, resolved))
    }

    @Test fun onlyMissingFieldsAreFilled() {
        val out = MetadataFill.fill(obj("id" to id, "title" to "Custom", "thumbnail" to "https://x/y.jpg"), id, resolved)!!
        assertEquals("Custom", out["title"].str())
        assertEquals("https://x/y.jpg", out["thumbnail"].str())
        assertEquals("Luis Fonsi", out["artist"].str())
    }

    @Test fun withoutResolvedMetadataStillGetsThumbnail() {
        val out = MetadataFill.fill(obj("id" to id, "title" to id), id, null)!!
        assertEquals(id, out["title"].str())   // nothing better known
        assertEquals("https://i.ytimg.com/vi/$id/mqdefault.jpg", out["thumbnail"].str())
    }

    @Test fun callerArtworkIsKeptWhenThumbnailIsFilled() {
        val out = MetadataFill.fill(obj("id" to id, "title" to "T", "artwork" to "https://lh3.googleusercontent.com/a=w1200-h1200"), id, resolved)!!
        assertEquals("https://i.ytimg.com/vi/$id/mqdefault.jpg", out["thumbnail"].str())
        assertEquals("https://lh3.googleusercontent.com/a=w1200-h1200", out["artwork"].str())
    }

    /** A caller's own thumbnail is never paired with a guessed artwork (they could show different images). */
    @Test fun artworkIsNotGuessedForCallerThumbnail() {
        val out = MetadataFill.fill(obj("id" to id, "title" to "T", "thumbnail" to "https://x/y.jpg"), id, resolved)!!
        assertNull(out["artwork"])
    }

    @Test fun withoutResolvedMetadataStillGetsArtwork() {
        val out = MetadataFill.fill(obj("id" to id), id, null)!!
        assertEquals("https://i.ytimg.com/vi/$id/maxresdefault.jpg", out["artwork"].str())
    }
}
