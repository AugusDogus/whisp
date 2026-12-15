package whisp.chat.observability

import java.net.URI
import java.net.URISyntaxException

/**
 * Removes personal data and secrets from text before it leaves the device in a crash
 * report, breadcrumb, or analytics event: emails, tokens, cookies, credentials, URL
 * paths and queries (signed upload URLs), and identifiers (user, message, delivery,
 * and job ids). Applied in Sentry's `beforeSend` and `beforeBreadcrumb` and PostHog's
 * `beforeSend`. Keep in sync with the iOS `TelemetryScrubber`.
 */
object TelemetryScrubber {
    const val REDACTED = "[redacted]"

    /** Keys whose values are dropped whole, whatever they contain. */
    private val sensitiveKey = Regex(
        "(?i)(token|cookie|authorization|auth_|password|secret|session|email|signature|plaintext|caption|^body$|^payload$|^(message|job|delivery|recipient|device|account|group|friend)[_-]?id$|^file[_-]?path$|^search$|" +
            "api[_-]?key|dsn|query|fragment|^title$|^text$|^label$|^name$|^username$|^user_?id$|^ip_?address$)",
    )

    private val url = Regex("""\b[A-Za-z][A-Za-z0-9+.-]*://[^\s"'<>]+""")

    private val rules: List<Pair<Regex, String>> = listOf(
        // Emails before URLs so `user@host` is not read as a URL authority.
        Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""") to "[email]",
        Regex("""(?i)\b(bearer|basic)\s+[A-Za-z0-9._~+/=-]+""") to "$1 $REDACTED",
        Regex(
            """(?i)\b([\w.-]*(?:token|cookie|secret|password|session|signature|authorization|api[_-]?key)[\w.-]*)""" +
                """(\s*[=:]\s*)("[^"]*"|[^\s;,&"]+)""",
        ) to "$1$2$REDACTED",
        Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""") to "[id]",
        // Opaque ids and tokens: long runs mixing letters and digits.
        Regex("""\b(?=[A-Za-z0-9_-]*[0-9])(?=[A-Za-z0-9_-]*[A-Za-z])[A-Za-z0-9_-]{16,}\b""") to "[id]",
        Regex("""(?=[A-Za-z0-9+/]*[0-9])(?=[A-Za-z0-9+/]*[a-z])(?=[A-Za-z0-9+/]*[A-Z])[A-Za-z0-9+/]{32,}={0,2}""") to
            REDACTED,
        // Discord snowflakes and other numeric ids.
        Regex("""\b[0-9]{12,}\b""") to "[id]",
    )

    /** Text with URLs reduced to their origin and personal data replaced. */
    fun scrub(text: String): String {
        var result = url.replace(text) { scrubUrl(it.value) }
        for ((pattern, template) in rules) result = pattern.replace(result, template)
        return result
    }

    /** A URL reduced to scheme and host; the path, query, and fragment can carry ids and signatures. */
    fun scrubUrl(raw: String): String {
        val uri = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            null
        }
        val scheme = uri?.scheme
        val host = uri?.host
        if (scheme == null || host == null) {
            // Not a URL we can take apart: keep only its scheme.
            val prefix = raw.substringBefore("://", missingDelimiterValue = "")
            return if (prefix.isEmpty()) REDACTED else "$prefix://$REDACTED"
        }
        val port = if (uri.port >= 0) ":${uri.port}" else ""
        val path = uri.rawPath.orEmpty()
        val hasMore = (path.isNotEmpty() && path != "/") || uri.rawQuery != null || uri.rawFragment != null
        return "$scheme://$host$port${if (hasMore) "/$REDACTED" else ""}"
    }

    fun isSensitive(key: String): Boolean = sensitiveKey.containsMatchIn(key)

    /** Scrubs every string in a JSON-like value; drops values under sensitive keys. */
    fun scrubValue(value: Any?): Any? = when (value) {
        is String -> scrub(value)
        is Map<*, *> -> value.entries.associate { (key, entry) ->
            key to if (key is String) scrubEntry(key, entry) else scrubValue(entry)
        }
        is List<*> -> value.map(::scrubValue)
        else -> value
    }

    fun scrubMap(map: Map<String, Any?>): Map<String, Any?> = map.mapValues { (key, value) -> scrubEntry(key, value) }

    fun scrubEntry(key: String, value: Any?): Any? = when {
        isSensitive(key) -> REDACTED
        key == "url" && value is String -> scrubUrl(value)
        else -> scrubValue(value)
    }
}
