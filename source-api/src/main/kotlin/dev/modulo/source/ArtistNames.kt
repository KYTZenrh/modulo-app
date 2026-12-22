package dev.modulo.source

/**
 * Display-only cleanup of channel-style artist names ("LuisFonsiVEVO", "Queen - Topic").
 * Stored data is never rewritten; this is applied where a name is shown (UI, media notification).
 * Mirrored in the web UI (assets/web/names.js); both are tested against
 * tools/tests/artist-names.vectors.json.
 */
object ArtistNames {
    private val SUFFIX = Regex("""\s*(?:-\s*Topic|VEVO|Official(?:\s+(?:Channel|Music))?|Oficial)\s*$""", RegexOption.IGNORE_CASE)
    /** A suffix glued to the name without a space ("LuisFonsiVEVO", "BadBunnyOficial") marks a concatenated channel name. */
    private val GLUED = Regex("""(?<=[\p{L}\p{N}])(?:VEVO|Official|Oficial)$""", RegexOption.IGNORE_CASE)
    private const val MONTH = "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?"
    private val DATES = listOf(
        Regex("""^\d{1,2}\s+$MONTH\s+\d{4}$""", RegexOption.IGNORE_CASE),          // 4 Apr 2013
        Regex("""^$MONTH\s+\d{1,2},?\s+\d{4}$""", RegexOption.IGNORE_CASE),        // Jul 17, 2022
        Regex("""^\d{4}-\d{2}-\d{2}$"""),                                           // 2022-07-17
        Regex("""^\d+\s+(?:second|minute|hour|day|week|month|year)s?\s+ago$""", RegexOption.IGNORE_CASE),
    )

    /** True for upload dates that some search results put in the uploader/artist field. */
    fun isDateLike(s: String?): Boolean = s != null && DATES.any { it.matches(s.trim()) }

    private fun compact(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** "LuisFonsi" -> "Luis Fonsi"; keeps "McCartney"/"MacDonald" and all-caps names. */
    fun splitCamel(s: String): String {
        if (s.any { it.isWhitespace() }) return s
        return s.replace(Regex("(Ma?c)([A-Z])"), "$1\u0000$2")
            .replace(Regex("([a-zß-ÿ])([A-ZÀ-Þ])"), "$1 $2")
            .replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
            .replace("\u0000", "")
    }

    /** Name to show for [artist] given the track [title], or null if there is nothing sensible to show. */
    fun display(artist: String?, title: String?): String? {
        val raw = artist?.trim().orEmpty()
        if (raw.isEmpty() || isDateLike(raw)) return null
        val stripped = raw.replace(SUFFIX, "").trim().ifEmpty { raw }
        // "Artist - Title" in the title, where Artist matches the channel: the title's spelling is the real name.
        val m = title?.let { Regex("""^(.+?)\s+[-–—]\s+.+$""").find(it.trim()) }
        if (m != null) {
            val left = m.groupValues[1].trim()
            val a = compact(left); val b = compact(stripped)
            if (a.isNotEmpty() && b.isNotEmpty() && (a == b || a.startsWith(b) || b.startsWith(a))) return left
        }
        // Only glued-suffix channels are reliably concatenated names; other one-word names ("OneRepublic") stay.
        return if (GLUED.containsMatchIn(raw)) splitCamel(stripped) else stripped
    }
}
