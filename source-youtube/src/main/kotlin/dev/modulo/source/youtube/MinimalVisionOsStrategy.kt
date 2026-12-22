package dev.modulo.source.youtube

import dev.modulo.source.FailureKind
import dev.modulo.source.PlaybackStrategy
import dev.modulo.source.ResolvedStream
import dev.modulo.source.SourceException
import dev.modulo.source.TrackMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import kotlin.random.Random

/**
 * Option (c): a minimal InnerTube client of our own. One visitor_id call + one player call with the
 * VISIONOS client (request shape taken from NewPipeExtractor v0.27.1, GPL-3.0). No JavaScript,
 * no signature cipher, no n-parameter transform: if YouTube returns a cipher-protected or
 * n-throttled URL for this client, this strategy fails and that is the point of measuring it.
 */
class MinimalVisionOsStrategy(private val http: OkHttpClient) : PlaybackStrategy {
    override val id = "minimal-visionos"
    override val description = "Own minimal InnerTube client (VISIONOS 1.04), no JS"
    override val timeoutMs = 5_000L

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun resolve(trackId: String): ResolvedStream = withContext(Dispatchers.IO) {
        val visitorData = post("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false", body(null, null))
            .obj("responseContext")?.str("visitorData")
            ?: throw SourceException(FailureKind.PARSE, "visitor_id response has no visitorData")

        val player = post(
            "https://youtubei.googleapis.com/youtubei/v1/player?prettyPrint=false&t=${nonce(12)}&id=$trackId",
            body(visitorData, trackId),
        )
        val status = player.obj("playabilityStatus")
        val st = status?.str("status")
        if (st != "OK") {
            val reason = listOfNotNull(st, status?.str("reason")).joinToString(": ")
            val kind = when (st) {
                "LOGIN_REQUIRED", "AGE_CHECK_REQUIRED", "CONTENT_CHECK_REQUIRED" -> FailureKind.AGE_OR_SIGN_IN
                "UNPLAYABLE", "ERROR" -> FailureKind.UNAVAILABLE
                else -> FailureKind.UNKNOWN
            }
            throw SourceException(kind, "playabilityStatus=$reason")
        }
        val formats = player.obj("streamingData")?.get("adaptiveFormats")?.jsonArray?.map { it.jsonObject }.orEmpty()
        val audio = formats.filter { it.str("mimeType")?.startsWith("audio/") == true }
        if (audio.isEmpty()) throw SourceException(FailureKind.UNAVAILABLE, "No audio formats in streamingData")
        val plain = audio.filter { it.str("url") != null }
        if (plain.isEmpty()) throw SourceException(FailureKind.PARSE, "Only signatureCipher formats; needs JS cipher solver")
        val best = plain.maxBy { it["bitrate"]?.jsonPrimitive?.int ?: 0 }
        val url = best.str("url")!!
        val details = player.obj("videoDetails")
        ResolvedStream(
            trackId = trackId,
            strategyId = id,
            url = url,
            headers = mapOf("User-Agent" to NewPipeStrategy.VISIONOS_UA),
            mimeType = best.str("mimeType")?.substringBefore(';'),
            bitrate = best["bitrate"]?.jsonPrimitive?.int,
            contentLength = best.str("contentLength")?.toLongOrNull(),
            expiresAtMs = expiryFromUrl(url),
            metadata = TrackMetadata(details?.str("title"), details?.str("author"), details?.str("lengthSeconds")?.toLongOrNull()?.times(1000)),
            notes = mapOf(
                "client" to "VISIONOS",
                "poToken" to "false",
                "itag" to (best["itag"]?.jsonPrimitive?.int?.toString() ?: "?"),
                "hasNParam" to Regex("[?&]n=").containsMatchIn(url).toString(),
            ),
        )
    }

    private fun body(visitorData: String?, videoId: String?): String = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "VISIONOS"); put("clientVersion", "1.04"); put("clientScreen", "WATCH")
                put("platform", "MOBILE"); if (visitorData != null) put("visitorData", visitorData)
                put("deviceMake", "Apple"); put("deviceModel", "RealityDevice17,1")
                put("osName", "visionOS"); put("osVersion", "26.6.0.23O770")
                put("hl", "en"); put("gl", "US"); put("utcOffsetMinutes", 0)
            }
            putJsonObject("request") { put("useSsl", true) }
            putJsonObject("user") { put("lockedSafetyMode", false) }
        }
        if (videoId != null) {
            put("videoId", videoId); put("cpn", nonce(16)); put("contentCheckOk", true); put("racyCheckOk", true)
        }
    }.toString()

    private fun post(url: String, body: String): JsonObject {
        val req = Request.Builder().url(url)
            .header("User-Agent", NewPipeStrategy.VISIONOS_UA)
            .header("X-Goog-Api-Format-Version", "2")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        try {
            http.newCall(req).execute().use { r ->
                val text = r.body.string()
                if (r.code == 403) throw SourceException(FailureKind.FORBIDDEN_403, "Player API HTTP 403", 403)
                if (!r.isSuccessful) throw SourceException(FailureKind.NETWORK, "Player API HTTP ${r.code}: ${text.take(200)}", r.code)
                return json.parseToJsonElement(text).jsonObject
            }
        } catch (e: IOException) {
            throw SourceException(FailureKind.NETWORK, e.message ?: "io", cause = e)
        }
    }

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.str(key: String) = (this[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content

    private fun nonce(n: Int): String {
        val a = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"
        return (1..n).map { a[Random.nextInt(a.length)] }.joinToString("")
    }
}
