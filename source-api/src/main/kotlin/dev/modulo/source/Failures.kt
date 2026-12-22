package dev.modulo.source

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Failure classes required by the spec. Every failed attempt is mapped to exactly one. */
enum class FailureKind {
    /** HTTP 403 from the player API or the media server (missing PO token, expired URL, ...). */
    FORBIDDEN_403,
    /** Region-locked, removed, private, or otherwise not available. */
    UNAVAILABLE,
    /** Age-restricted, "sign in to confirm you're not a bot", premium-only. */
    AGE_OR_SIGN_IN,
    /** DNS, connection reset, other HTTP errors. */
    NETWORK,
    /** Strategy did not finish within its time budget. */
    TIMEOUT,
    /** The player could not decode the returned media. */
    DECODE,
    /** Response did not have the shape we expected (YouTube changed something). */
    PARSE,
    UNKNOWN,
}

class SourceException(
    val kind: FailureKind,
    message: String,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/** Best-effort classification of exceptions that were not already [SourceException]s. */
fun classify(t: Throwable): SourceException {
    if (t is SourceException) return t
    val chain = generateSequence(t) { it.cause }.take(8).toList()
    chain.firstOrNull { it is SourceException }?.let { return it as SourceException }
    val text = chain.joinToString(" | ") { "${it::class.simpleName}: ${it.message}" }
    val lower = text.lowercase()
    val status = Regex("""\b(?:http|status|code)[^0-9]{0,12}([1-5]\d\d)\b""").find(lower)?.groupValues?.get(1)?.toIntOrNull()
    val kind = when {
        status == 403 || "403" in lower && "forbidden" in lower -> FailureKind.FORBIDDEN_403
        chain.any { it is SocketTimeoutException } || "timeout" in lower || "timed out" in lower -> FailureKind.TIMEOUT
        "age" in lower && "restrict" in lower || "sign in" in lower || "login_required" in lower ||
            "not a bot" in lower || "premium" in lower -> FailureKind.AGE_OR_SIGN_IN
        "geographic" in lower || "not available in your country" in lower || "unavailable" in lower ||
            "private" in lower || "removed" in lower -> FailureKind.UNAVAILABLE
        chain.any { it is UnknownHostException || it is IOException } -> FailureKind.NETWORK
        "parse" in lower || "json" in lower -> FailureKind.PARSE
        else -> FailureKind.UNKNOWN
    }
    return SourceException(kind, text.take(500), status, t)
}
