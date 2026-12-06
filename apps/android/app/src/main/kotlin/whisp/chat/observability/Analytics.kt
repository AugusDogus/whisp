package whisp.chat.observability

import android.content.Context
import com.posthog.PostHog
import com.posthog.PostHogEvent
import com.posthog.android.PostHogAndroid
import com.posthog.android.PostHogAndroidConfig
import whisp.chat.core.Account

/**
 * PostHog product analytics (posthog-android), replacing `posthog-react-native`.
 * Matches the Expo app: manual screen events named after routes
 * (`captureScreens: false`), touch autocapture (`captureTouches: true`), and session
 * replay off unless the build opts in. Element text is removed in `beforeSend`.
 */
object Analytics {
    fun start(context: Context, settings: ObservabilitySettings.PostHog) {
        val config = if (settings.host != null) {
            PostHogAndroidConfig(settings.apiKey, settings.host)
        } else {
            PostHogAndroidConfig(settings.apiKey)
        }
        config.captureScreenViews = false
        config.captureApplicationLifecycleEvents = false
        config.captureDeepLinks = false
        config.captureElementInteractions = true
        config.surveys = false
        config.sessionReplay = settings.sessionReplay
        config.sessionReplayConfig.maskAllTextInputs = true
        config.sessionReplayConfig.maskAllImages = true
        config.addBeforeSend { event -> scrub(event) }
        PostHogAndroid.setup(context, config)
    }

    /**
     * Same identity as the Expo app: the user id, with the name as a person property.
     * The native core does not expose the email the Expo app also sent.
     */
    fun identify(account: Account) {
        PostHog.identify(account.id, userProperties = mapOf("name" to account.name))
    }

    fun reset() {
        PostHog.reset()
    }

    /** Resets only an identified install, so each signed-out launch keeps its anonymous id. */
    fun resetIfIdentified() {
        if (PostHog.distinctId() != PostHog.getAnonymousId()) PostHog.reset()
    }

    fun screen(screen: Screen, replayEnabled: Boolean) {
        PostHog.screen(screen.routeName)
        if (!replayEnabled) return
        if (screen.showsMedia) {
            PostHog.stopSessionReplay()
        } else if (!PostHog.isSessionReplayActive()) {
            PostHog.startSessionReplay(resumeCurrent = true)
        }
    }

    fun scrub(event: PostHogEvent): PostHogEvent {
        val properties = event.properties ?: return event
        properties.remove("\$el_text")
        (properties["\$elements_chain"] as? String)?.let { properties["\$elements_chain"] = scrubElementsChain(it) }
        return event
    }

    private val elementText =
        Regex("""(?<=[:"])(text|attr__aria-label|attr__title|attr__placeholder|attr__value)="(?:[^"\\]|\\.)*"""")

    /** Keeps element classes and ids; drops text and labels (friends' names, captions). */
    fun scrubElementsChain(chain: String): String = emptyAttributes.replace(elementText.replace(chain, ""), "")

    /** The `:` left behind when every attribute of an element was removed. */
    private val emptyAttributes = Regex(""":(?=;|$)""")
}
