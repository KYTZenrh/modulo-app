package dev.modulo.source.youtube

import dev.modulo.source.FailureKind
import dev.modulo.source.PlaybackStrategy
import dev.modulo.source.ResolvedStream
import dev.modulo.source.SourceException
import dev.modulo.source.TrackMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import java.io.IOException

/** Option (b): NewPipeExtractor used as a library (GPL-3.0). */
class NewPipeStrategy(private val http: OkHttpClient) : PlaybackStrategy {
    override val id = "newpipe"
    override val description = "NewPipeExtractor v0.27.1 (VISIONOS client, progressive audio)"
    override val timeoutMs = 8_000L

    override suspend fun resolve(trackId: String): ResolvedStream = withContext(Dispatchers.IO) {
        ensureInit(http)
        val extractor = ServiceList.YouTube.getStreamExtractor("https://www.youtube.com/watch?v=$trackId")
        try {
            extractor.fetchPage()
        } catch (e: AgeRestrictedContentException) { throw SourceException(FailureKind.AGE_OR_SIGN_IN, e.message ?: "age", cause = e)
        } catch (e: SignInConfirmNotBotException) { throw SourceException(FailureKind.AGE_OR_SIGN_IN, e.message ?: "bot check", cause = e)
        } catch (e: YoutubeMusicPremiumContentException) { throw SourceException(FailureKind.AGE_OR_SIGN_IN, e.message ?: "premium", cause = e)
        } catch (e: PaidContentException) { throw SourceException(FailureKind.AGE_OR_SIGN_IN, e.message ?: "paid", cause = e)
        } catch (e: GeographicRestrictionException) { throw SourceException(FailureKind.UNAVAILABLE, e.message ?: "geo", cause = e)
        } catch (e: PrivateContentException) { throw SourceException(FailureKind.UNAVAILABLE, e.message ?: "private", cause = e)
        } catch (e: ContentNotAvailableException) { throw SourceException(FailureKind.UNAVAILABLE, e.message ?: "unavailable", cause = e)
        } catch (e: ReCaptchaException) { throw SourceException(FailureKind.AGE_OR_SIGN_IN, "HTTP 429 / reCAPTCHA", 429, e)
        } catch (e: ParsingException) { throw SourceException(FailureKind.PARSE, e.message ?: "parse", cause = e)
        } catch (e: IOException) { throw SourceException(FailureKind.NETWORK, e.message ?: "io", cause = e) }

        val audio = extractor.audioStreams
            .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            .maxByOrNull { it.averageBitrate }
            ?: throw SourceException(FailureKind.UNAVAILABLE, "NewPipe returned no progressive audio stream")

        ResolvedStream(
            trackId = trackId,
            strategyId = id,
            url = audio.content,
            headers = mapOf("User-Agent" to VISIONOS_UA),
            mimeType = audio.format?.mimeType,
            bitrate = audio.averageBitrate,
            expiresAtMs = expiryFromUrl(audio.content),
            metadata = TrackMetadata(extractor.name, extractor.uploaderName, extractor.length * 1000),
            notes = mapOf("client" to "VISIONOS", "itag" to audio.itag.toString(), "codec" to (audio.codec ?: "?"), "poToken" to "false"),
        )
    }

    private class OkHttpDownloader(private val http: OkHttpClient) : Downloader() {
        override fun execute(request: Request): Response {
            val body = request.dataToSend()?.toRequestBody()
            val builder = okhttp3.Request.Builder().method(request.httpMethod(), body).url(request.url())
                .header("User-Agent", BROWSER_UA)
            request.headers().forEach { (name, values) ->
                builder.removeHeader(name)
                values.forEach { builder.addHeader(name, it) }
            }
            http.newCall(builder.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(), r.body.string(), r.request.url.toString())
            }
        }
    }

    companion object {
        // NewPipe's own default (latest Firefox ESR), used for its watch-page requests.
        private const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:153.0) Gecko/20100101 Firefox/153.0"
        // Media requests are made with the same UA the VISIONOS player request used (NewPipe's getVisionOsUserAgent).
        const val VISIONOS_UA = "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; US)"

        @Volatile private var initialized = false

        @Synchronized fun ensureInit(http: OkHttpClient) {
            if (!initialized) { NewPipe.init(OkHttpDownloader(http)); initialized = true }
        }
    }
}

internal fun expiryFromUrl(url: String): Long? =
    Regex("""[?&]expire=(\d+)""").find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000)
