package dev.modulo.app.playback

import dev.modulo.app.core.JSON
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YtMusicRadioTest {
    @Test fun parsesPanelItemsWrappersAndBylines() {
        val j = JSON.parseToJsonElement("""{"contents":{"x":{"playlistPanelRenderer":{"contents":[
          {"playlistPanelVideoRenderer":{"videoId":"kJQP7kiw5Fk","title":{"runs":[{"text":"Despacito"}]},
            "longBylineText":{"runs":[{"text":"Luis Fonsi","navigationEndpoint":{"browseEndpoint":{"browseId":"UCabc"}}},{"text":" & "},{"text":"Daddy Yankee"},{"text":" • "},{"text":"9.1B views"}]},
            "lengthText":{"runs":[{"text":"4:42"}]},"thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/kJQP7kiw5Fk/hq720.jpg?sqp=x"}]}}},
          {"playlistPanelVideoWrapperRenderer":{"primaryRenderer":{"playlistPanelVideoRenderer":{"videoId":"DiItGE3eAyQ","title":{"runs":[{"text":"Con Calma"}]},
            "longBylineText":{"runs":[{"text":"Daddy Yankee"}]},"lengthText":{"runs":[{"text":"1:02:03"}]},
            "thumbnail":{"thumbnails":[{"url":"https://lh3.googleusercontent.com/a=w60-h60-l90-rj"}]}}}}},
          {"automixPreviewVideoRenderer":{}},
          {"playlistPanelVideoRenderer":{"videoId":"bad id"}}]}}}}""")
        val items = YtMusicRadio.parse(j)
        assertEquals(listOf("kJQP7kiw5Fk", "DiItGE3eAyQ"), items.map { it.id })
        assertEquals("Luis Fonsi & Daddy Yankee", items[0].artist); assertEquals("UCabc", items[0].artistId)
        assertEquals(282_000L, items[0].durationMs); assertEquals(3_723_000L, items[1].durationMs)
        assertEquals("https://lh3.googleusercontent.com/a=w1200-h1200-l90-rj", items[1].artwork)
        assertNull(YtMusicRadio.clockMs("live"))
    }
}
