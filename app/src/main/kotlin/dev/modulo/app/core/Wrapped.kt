package dev.modulo.app.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Wrapped: a private, on-device listening log (only written after the user agreed, setting
 * `wrappedConsent`). One JSON line per listen of at least [MIN_MS], in `wrapped/plays-<year>.jsonl`.
 * Nothing here leaves the phone. Wrapped can only be watched in December; the year's
 * own one opens on the 1st. The log itself is kept, for the next years' comparison.
 */
class Wrapped(private val dir: File, private val zone: () -> ZoneId = { ZoneId.systemDefault() }) {
    private fun file(year: Int) = File(dir, "plays-$year.jsonl")

    @Synchronized fun record(track: JsonObject, ms: Long, at: Long = System.currentTimeMillis()) {
        val id = track["id"].str() ?: return
        if (ms < MIN_MS) return
        dir.mkdirs()
        val line = obj("at" to at, "ms" to ms, "id" to id, "title" to track["title"].str(), "artist" to (track["artist"].str() ?: track["subtitle"].str()),
            "artistId" to track["artistId"].str(), "thumbnail" to track["thumbnail"].str(), "artwork" to track["artwork"].str(), "durationMs" to track["durationMs"].long())
        file(yearOf(at)).appendText(line.toString() + "\n")
    }

    @Synchronized fun plays(year: Int): List<JsonObject> {
        val f = file(year)
        if (!f.exists()) return emptyList()
        return f.readLines().mapNotNull { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
    }

    @Synchronized fun years(): List<Int> = dir.listFiles().orEmpty().mapNotNull { Regex("plays-(\\d{4})\\.jsonl").matchEntire(it.name)?.groupValues?.get(1)?.toInt() }.sorted()

    @Synchronized fun clear() { dir.deleteRecursively() }

    fun export(): JsonObject = JsonObject(years().associate { it.toString() to toJson(plays(it)) })

    /** Adds the records this phone does not have yet; malformed ones are skipped. */
    @Synchronized fun import(j: JsonObject) {
        for ((y, list) in j) {
            val year = y.toIntOrNull()?.takeIf { it in 2000..9999 } ?: continue
            val all = (plays(year) + list.arr().filterIsInstance<JsonObject>().filter { it["id"].str() != null && it["at"].long() != null && it["ms"].long() != null })
                .distinctBy { it["at"].long() to it["id"].str() }.sortedBy { it["at"].long() }
            if (all.isEmpty()) continue
            dir.mkdirs()
            val tmp = File(dir, "import.tmp").apply { writeText(all.joinToString("") { "$it\n" }) }
            java.nio.file.Files.move(tmp.toPath(), file(year).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun stats(year: Int): JsonObject = compute(year, plays(year), zone())

    private fun yearOf(at: Long) = Instant.ofEpochMilli(at).atZone(zone()).year

    companion object {
        /** A listen counts after 30 s, like a stream on the big services. */
        const val MIN_MS = 30_000L

        /** The Wrapped that is open on [today]: this year's in December, else none. */
        fun openYear(today: LocalDate): Int? = today.year.takeIf { today.monthValue == 12 }

        /** Channel names of music videos -> artist: "LuisFonsiVEVO" -> "LuisFonsi", "Adele - Topic" -> "Adele". */
        fun cleanArtist(s: String?): String? = s?.replace(Regex("""\s*-\s*Topic$|\s*VEVO$|\s+Official$""",RegexOption.IGNORE_CASE), "")
            ?.replace(Regex("^official(?=\\S{3,}$)"), "")?.trim()?.ifEmpty { null }   // "officialpsy" -> "psy"

        /** Comparison key: "Luis Fonsi" = "LuisFonsi". */
        fun key(s: String): String = s.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { s.trim().lowercase() }

        /** Listening style: one artist dominates > the same songs again and again > always someone new > a bit of all. */
        fun style(topShare: Long, plays: Int, songs: Int, artists: Int): String = when {
            topShare >= 35 && artists > 1 -> "superfan"
            plays >= songs * 4 -> "repeater"
            artists * 100 >= plays * 45 -> "explorer"
            else -> "allrounder"
        }

        /** Pure; unit-tested. */
        fun compute(year: Int, plays: List<JsonObject>, zone: ZoneId): JsonObject {
            val ps = plays.mapNotNull { p0 -> val at = p0["at"].long() ?: return@mapNotNull null
                val p = JsonObject(p0 + ("artist" to toJson(cleanArtist(p0["artist"].str()))))
                Triple(p, Instant.ofEpochMilli(at).atZone(zone), p["ms"].long() ?: 0L) }
                .filter { it.second.year == year }.sortedBy { it.second }
            val totalMs = ps.sumOf { it.third }
            fun track(p: JsonObject) = obj("id" to p["id"].str(), "title" to p["title"].str(), "artist" to p["artist"].str(), "artistId" to p["artistId"].str(),
                "thumbnail" to p["thumbnail"].str(), "artwork" to p["artwork"].str(), "durationMs" to p["durationMs"].long())

            val songs = ps.groupBy { it.first["id"].str() }.values.map { g -> Triple(g.last().first, g.size, g.sumOf { it.third }) }
                .sortedWith(compareByDescending<Triple<JsonObject, Int, Long>> { it.second }.thenByDescending { it.third })
            val artists = ps.filter { !it.first["artist"].str().isNullOrBlank() }.groupBy { key(it.first["artist"].str()!!) }.values.map { g ->
                val top = g.groupBy { it.first["id"].str() }.values.maxBy { it.size }.last().first
                obj("name" to g.groupingBy { it.first["artist"].str()!!.trim() }.eachCount().maxBy { it.value }.key,   // most used spelling
                    "artistId" to g.firstNotNullOfOrNull { it.first["artistId"].str() },
                    "minutes" to g.sumOf { it.third } / 60_000, "plays" to g.size, "ms" to g.sumOf { it.third }, "song" to track(top))
            }.sortedByDescending { it["ms"].long() }

            val months = LongArray(12).also { m -> ps.forEach { m[it.second.monthValue - 1] += it.third } }
            val hours = LongArray(24).also { h -> ps.forEach { h[it.second.hour] += it.third } }
            val hoursOf = linkedMapOf("morning" to (5..11).toList(), "afternoon" to (12..16).toList(), "evening" to (17..21).toList(), "night" to (22..23) + (0..4))
            val parts = hoursOf.mapValues { (_, hs) -> hs.sumOf { hours[it] } }
            val byDay = ps.groupBy { it.second.toLocalDate() }.mapValues { (_, g) -> g.sumOf { it.third } }
            var streak = 0; var best = 0; var prev: LocalDate? = null
            for (d in byDay.keys.sorted()) { streak = if (prev != null && d == prev.plusDays(1)) streak + 1 else 1; best = maxOf(best, streak); prev = d }
            val topDay = byDay.maxByOrNull { it.value }
            val share = if (totalMs > 0 && artists.isNotEmpty()) artists[0]["ms"].long()!! * 100 / totalMs else 0
            val journey = songs.firstOrNull()?.let { (p, _, _) ->
                val g = ps.filter { it.first["id"].str() == p["id"].str() }
                val best = g.groupBy { it.second.toLocalDate() }.maxBy { it.value.size }
                obj("months" to (1..12).map { m -> g.count { it.second.monthValue == m } }, "first" to g.first().second.toLocalDate().toString(),
                    "bestDay" to best.key.toString(), "bestDayPlays" to best.value.size)
            }

            /** The song played most in some part of the year. */
            fun songOf(part: List<Triple<JsonObject, java.time.ZonedDateTime, Long>>) =
                part.groupBy { it.first["id"].str() }.values.maxByOrNull { it.size }?.let { track(it.last().first) }
            val peak = if (totalMs > 0) months.indices.maxBy { months[it] } + 1 else null
            val time = if (totalMs > 0) parts.maxBy { it.value }.key else null

            return obj(
                "year" to year, "plays" to ps.size, "minutes" to totalMs / 60_000,
                "songCount" to songs.size, "artistCount" to artists.size, "days" to byDay.size, "longestStreak" to best,
                "topSongs" to songs.take(5).map { (p, n, ms) -> JsonObject(track(p) + obj("plays" to n, "minutes" to ms / 60_000)) },
                "topArtists" to artists.take(5),
                "topArtistShare" to share,
                "playlist" to songs.take(100).map { track(it.first) },
                "topSongJourney" to journey,
                "style" to if (ps.isEmpty()) null else style(share, ps.size, songs.size, artists.size),
                "months" to months.map { it / 60_000 }, "peakMonth" to peak,
                "peakMonthSong" to songOf(ps.filter { it.second.monthValue == peak }),
                "timeOfDay" to time, "timeOfDaySong" to songOf(ps.filter { it.second.hour in hoursOf[time].orEmpty() }),
                "topDay" to topDay?.let { obj("date" to it.key.toString(), "minutes" to it.value / 60_000) },
                "firstSong" to ps.firstOrNull()?.let { JsonObject(track(it.first) + obj("date" to it.second.toLocalDate().toString())) },
            )
        }
    }
}
