package whisp.chat.observability

import java.net.URI
import java.net.URISyntaxException

/**
 * Crash reporting and analytics settings from Gradle properties (`whisp.sentryDsn`,
 * `whisp.posthogApiKey`, `whisp.posthogHost`, `whisp.posthogSessionReplay`), compiled
 * into BuildConfig. There are no defaults in source: a build without them runs with
 * both SDKs off. Keep in sync with the iOS `ObservabilitySettings`.
 */
data class ObservabilitySettings(
    val sentry: Sentry?,
    val postHog: PostHog?,
    val issues: List<Issue>,
) {
    data class Sentry(val dsn: String, val environment: String)

    /** [host] null uses the SDK's default ingestion host. */
    data class PostHog(val apiKey: String, val host: String?, val sessionReplay: Boolean)

    /** A value the build set but that cannot be used. The SDK it belongs to stays off. */
    enum class Issue(val message: String) {
        INVALID_SENTRY_DSN(
            "whisp.sentryDsn is not an https Sentry DSN; crash reporting is off. Fix the Gradle property and rebuild.",
        ),
        INVALID_POSTHOG_HOST(
            "whisp.posthogHost is not an https origin; analytics are off. Fix the Gradle property and rebuild.",
        ),
    }

    val enabled: Boolean get() = sentry != null || postHog != null

    companion object {
        fun parse(
            sentryDsn: String,
            postHogApiKey: String,
            postHogHost: String,
            sessionReplay: Boolean,
            isDebug: Boolean,
        ): ObservabilitySettings {
            val issues = mutableListOf<Issue>()
            val sentry = sentryDsn.trim().takeIf { it.isNotEmpty() }?.let { dsn ->
                if (isValidDsn(dsn)) {
                    Sentry(dsn, if (isDebug) "development" else "production")
                } else {
                    issues += Issue.INVALID_SENTRY_DSN
                    null
                }
            }
            val postHog = postHogApiKey.trim().takeIf { it.isNotEmpty() }?.let { apiKey ->
                val rawHost = postHogHost.trim().takeIf { it.isNotEmpty() }
                val host = rawHost?.let(::httpsOrigin)
                if (rawHost != null && host == null) {
                    issues += Issue.INVALID_POSTHOG_HOST
                    null
                } else {
                    PostHog(apiKey, host, sessionReplay)
                }
            }
            return ObservabilitySettings(sentry, postHog, issues)
        }

        /** `https://<public key>@<host>/<project id>`. */
        private fun isValidDsn(dsn: String): Boolean {
            val uri = parse(dsn) ?: return false
            return uri.scheme == "https" && !uri.userInfo.isNullOrEmpty() && !uri.host.isNullOrEmpty() &&
                (uri.path?.length ?: 0) > 1
        }

        private fun httpsOrigin(raw: String): String? {
            val uri = parse(raw) ?: return null
            val pathOk = uri.path.isNullOrEmpty() || uri.path == "/"
            val ok = uri.scheme == "https" && !uri.host.isNullOrEmpty() && pathOk && uri.query == null &&
                uri.userInfo == null
            return if (ok) raw.trimEnd('/') else null
        }

        private fun parse(raw: String): URI? = try {
            URI(raw)
        } catch (_: URISyntaxException) {
            null
        }
    }
}
