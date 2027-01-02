package whisp.chat.observability

import com.posthog.PostHogEvent
import io.sentry.Breadcrumb
import io.sentry.SentryEvent
import io.sentry.protocol.Device
import io.sentry.protocol.Message
import io.sentry.protocol.Request
import io.sentry.protocol.SentryException
import io.sentry.protocol.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import whisp.chat.core.Account
import whisp.chat.core.SessionState
import whisp.chat.ui.app.AppState
import whisp.chat.ui.app.Route

class CrashReportingScrubTest {
    @Test
    fun `beforeSend removes personal data and keeps the user id`() {
        val event = SentryEvent().apply {
            message = Message().apply { formatted = "open failed for ana@example.com token=abc123" }
            exceptions = listOf(SentryException().apply { value = "GET https://ufs.sh/f/key?sig=1 failed" })
            serverName = "Ana's Pixel"
            setTag("operation", "mls.open")
            setTag("session", "s3cr3t")
            setExtra("caption", "hi Ana")
            user = User().apply {
                id = "user-1"
                email = "ana@example.com"
                username = "ana"
                ipAddress = "10.0.0.1"
            }
            request = Request().apply {
                url = "https://whisp.chat/api/trpc/mls.open?input=%7B%22deliveryId%22%7D"
                queryString = "input=x"
                cookies = "__Secure-better-auth.session_token=abc"
                headers = mapOf("Authorization" to "Bearer abc")
            }
            contexts.setDevice(Device().apply { name = "Ana's Pixel"; model = "Pixel 9" })
            breadcrumbs = listOf(Breadcrumb().apply { message = "deep link whisp://open?d=1"; setData("email", "a@b.co") })
        }

        val scrubbed = CrashReporting.scrub(event)

        assertEquals("open failed for [email] token=[redacted]", scrubbed.message?.formatted)
        assertEquals("GET https://ufs.sh/[redacted] failed", scrubbed.exceptions?.single()?.value)
        assertNull(scrubbed.serverName)
        assertEquals("mls.open", scrubbed.getTag("operation"))
        assertEquals(TelemetryScrubber.REDACTED, scrubbed.getTag("session"))
        assertEquals(TelemetryScrubber.REDACTED, scrubbed.getExtra("caption"))
        assertEquals("user-1", scrubbed.user?.id)
        assertNull(scrubbed.user?.email)
        assertNull(scrubbed.user?.username)
        assertNull(scrubbed.user?.ipAddress)
        assertEquals("https://whisp.chat/[redacted]", scrubbed.request?.url)
        assertNull(scrubbed.request?.queryString)
        assertNull(scrubbed.request?.cookies)
        assertNull(scrubbed.request?.headers)
        assertNull(scrubbed.contexts.device?.name)
        assertEquals("Pixel 9", scrubbed.contexts.device?.model)
        val crumb = scrubbed.breadcrumbs?.single()
        assertEquals("deep link whisp://open/[redacted]", crumb?.message)
        assertEquals(TelemetryScrubber.REDACTED, crumb?.getData("email"))
    }

    @Test
    fun `records become Sentry breadcrumbs and events with their data`() {
        val record = TelemetryRecord.coreError(
            whisp.chat.core.CoreException.ProtocolFailure("mls.process", "bad"),
            action = "open whisp",
        )
        val event = CrashReporting.event(record)
        assertEquals("CoreError.ProtocolFailure", event.message?.formatted)
        assertEquals("mls.process", event.getTag("operation"))
        assertEquals("core", event.getTag("category"))
        assertEquals(listOf("core-error", "ProtocolFailure", "mls.process"), event.fingerprints)

        val crumb = CrashReporting.breadcrumb(record)
        assertEquals("core", crumb.category)
        assertEquals("open whisp", crumb.getData("action"))
    }
}

class AnalyticsScrubTest {
    @Test
    fun `autocapture element text and labels are removed, classes and ids kept`() {
        val chain = """Button:text="Send to Ana"attr__id="send"attr__aria-label="Ana Smith";View:nth-child="1""""
        assertEquals("""Button:attr__id="send";View:nth-child="1"""", Analytics.scrubElementsChain(chain))
    }

    @Test
    fun `beforeSend removes element text from events`() {
        val event = PostHogEvent(
            event = "\$autocapture",
            distinctId = "user-1",
            properties = mutableMapOf(
                "\$el_text" to "Ana",
                "\$elements_chain" to """Text:text="Ana"""",
                "\$screen_name" to "Friends",
            ),
        )
        val properties = Analytics.scrub(event).properties.orEmpty()
        assertEquals(true, properties["\$geoip_disable"])
        assertFalse(properties.containsKey("\$el_text"))
        assertEquals("Text", properties["\$elements_chain"])
        assertEquals("Friends", properties["\$screen_name"])
    }
}

class ObservabilitySettingsTest {
    @Test
    fun `nothing configured leaves both SDKs off`() {
        val settings = ObservabilitySettings.parse("", "  ", "", sessionReplay = true, isDebug = false)
        assertNull(settings.sentry)
        assertNull(settings.postHog)
        assertFalse(settings.enabled)
        assertTrue(settings.issues.isEmpty())
    }

    @Test
    fun `valid values enable the SDKs`() {
        val settings = ObservabilitySettings.parse(
            sentryDsn = "https://key@o1.ingest.example/42",
            postHogApiKey = "phc_test",
            postHogHost = "https://eu.i.posthog.com/",
            sessionReplay = false,
            isDebug = true,
        )
        assertEquals(ObservabilitySettings.Sentry("https://key@o1.ingest.example/42", "development"), settings.sentry)
        assertEquals(ObservabilitySettings.PostHog("phc_test", "https://eu.i.posthog.com", false), settings.postHog)
    }

    @Test
    fun `invalid values turn the SDK off and say why`() {
        val settings = ObservabilitySettings.parse(
            sentryDsn = "http://o1.ingest.example/42",
            postHogApiKey = "phc_test",
            postHogHost = "http://posthog.local",
            sessionReplay = false,
            isDebug = false,
        )
        assertNull(settings.sentry)
        assertNull(settings.postHog)
        assertEquals(
            listOf(ObservabilitySettings.Issue.INVALID_SENTRY_DSN, ObservabilitySettings.Issue.INVALID_POSTHOG_HOST),
            settings.issues,
        )
    }
}

class ScreenTest {
    @Test
    fun `screens use the Expo route names`() {
        assertEquals(Screen.SPLASH, Screen.of(AppState.Loading))
        assertEquals(Screen.LOGIN, Screen.of(AppState.SignedOut))
        assertEquals(Screen.ONBOARDING, Screen.of(onboarded = false, top = Route.Profile))
        assertEquals("Camera", Screen.of(onboarded = true, top = Route.Camera).routeName)
        assertEquals("Media", Screen.of(onboarded = true, top = Route.Camera, hasCapture = true).routeName)
        assertEquals("GroupSettings", Screen.of(onboarded = true, top = Route.GroupSettings("g1")).routeName)
        assertEquals("EncryptionRecovery", Screen.of(onboarded = true, top = Route.EncryptionRecovery).routeName)
    }

    @Test
    fun `screen names match the iOS Screen`() {
        // apps/ios/Whisp/Observability/Screen.swift, in its order.
        val ios = listOf(
            "Splash", "Login", "Onboarding", "Camera", "Media", "Viewer", "Friends", "AddFriends", "FriendProfile",
            "Group", "GroupSettings", "GroupAddMembers", "CreateGroup", "Profile", "Account", "Notifications",
            "Devices", "EncryptionRecovery", "BlockedAccounts", "Outbox",
        )
        assertEquals(ios, Screen.entries.map { it.routeName })
    }

    @Test
    fun `a friend's profile sheet over the friends list is its own screen`() {
        assertEquals(Screen.FRIEND_PROFILE, Screen.of(onboarded = true, top = Route.Friends, friendProfileOpen = true))
        assertEquals(Screen.FRIENDS, Screen.of(onboarded = true, top = Route.Friends, friendProfileOpen = false))
        // Only the friends list hosts that sheet.
        assertEquals(Screen.PROFILE, Screen.of(onboarded = true, top = Route.Profile, friendProfileOpen = true))
    }

    @Test
    fun `only camera, media and viewer screens pause replay`() {
        assertEquals(setOf(Screen.CAMERA, Screen.MEDIA, Screen.VIEWER), Screen.entries.filter { it.showsMedia }.toSet())
    }
}

class IdentityTrackerTest {
    private val ana = Account("ana", "Ana", null, null)
    private val bo = Account("bo", "Bo", null, null)

    @Test
    fun `identifies once per account and resets once per sign-out`() {
        val tracker = IdentityTracker()
        assertNull(tracker.next(SessionState.Unknown))
        assertEquals(IdentityTracker.Change.Identify(ana, previousAccount = false), tracker.next(SessionState.SignedIn(ana)))
        assertNull(tracker.next(SessionState.SignedIn(ana)))
        assertEquals(IdentityTracker.Change.Identify(bo, previousAccount = true), tracker.next(SessionState.SignedIn(bo)))
        assertEquals(IdentityTracker.Change.Reset, tracker.next(SessionState.SignedOut))
        assertNull(tracker.next(SessionState.SignedOut))
        assertEquals(IdentityTracker.Change.Identify(ana, previousAccount = false), tracker.next(SessionState.SignedIn(ana)))
    }

    @Test
    fun `a signed-out launch resets once`() {
        val tracker = IdentityTracker()
        assertEquals(IdentityTracker.Change.Reset, tracker.next(SessionState.SignedOut))
    }
}
