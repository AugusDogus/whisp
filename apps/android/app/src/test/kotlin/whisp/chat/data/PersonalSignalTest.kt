package whisp.chat.data

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.DiscordCosmetics
import whisp.chat.core.DiscordProfile
import whisp.chat.core.SessionState
import whisp.chat.testing.AvatarFixtures
import whisp.chat.testing.FakeCore
import whisp.chat.ui.theme.SignalHue

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class PersonalSignalTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val me = Account("me", "Augie", AvatarFixtures.url("parrot"), "augie")
    private val avatarLoads = mutableListOf<String>()

    private fun profile(accent: UInt?, avatar: String? = me.imageUrl) = DiscordProfile(
        "Augie", "augie", avatar,
        DiscordCosmetics(null, accent, null, null, null, emptyList(), Instant.EPOCH),
        needsRefresh = false,
    )

    /** On the test scheduler but outside the test's job: the session collector never finishes, and is cancelled after each test. */
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun cancelScopes() = scopes.forEach { it.cancel() }

    private fun TestScope.signal(core: FakeCore, preferences: AppPreferences = AppPreferences(context), avatars: (String) -> Bitmap? = ::fixture): PersonalSignal {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(dispatcher + SupervisorJob()).also(scopes::add)
        return PersonalSignal(core, preferences, scope, { url -> avatarLoads += url; avatars(url) }, dispatcher)
    }

    private fun fixture(url: String): Bitmap? = AvatarFixtures.Names.firstOrNull { AvatarFixtures.url(it) == url }?.let(AvatarFixtures::bitmap)

    private fun signedIn(profile: DiscordProfile) = FakeCore().apply {
        session = SessionState.SignedIn(me)
        onDiscordProfile = { profile }
    }

    private fun hueOf(signal: PersonalSignal): Float = (signal.hue.value as SignalHue.Turned).hue

    @Test
    fun `the accent is derived at sign-in without reading the photo`() = runTest {
        val signal = signal(signedIn(profile(accent = 0x1ABC9Cu)))
        signal.start()
        advanceUntilIdle()
        assertEquals(172f, hueOf(signal), 3f)
        assertTrue(avatarLoads.isEmpty())
    }

    @Test
    fun `no accent derives the photo's color once and caches it`() = runTest {
        val preferences = AppPreferences(context)
        signal(signedIn(profile(accent = null)), preferences).start()
        advanceUntilIdle()
        assertEquals(listOf(AvatarFixtures.url("parrot")), avatarLoads)
        val cached = requireNotNull(preferences.personalColor)
        assertEquals("avatar:${AvatarFixtures.url("parrot")}", cached.key)

        // The next launch paints the cached color at once and does not read the photo again.
        avatarLoads.clear()
        val relaunch = signal(signedIn(profile(accent = null)), preferences)
        relaunch.start()
        advanceUntilIdle()
        assertEquals(cached.hue, relaunch.hue.value)
        assertTrue(avatarLoads.isEmpty())
    }

    @Test
    fun `a changed profile derives again`() = runTest {
        val signal = signal(signedIn(profile(accent = null)))
        signal.start()
        advanceUntilIdle()
        val fromPhoto = hueOf(signal)

        signal.offer("me", profile(accent = 0x1ABC9Cu))
        advanceUntilIdle()
        assertEquals(172f, hueOf(signal), 3f)
        assertTrue(fromPhoto !in 165f..180f)

        // Removing the accent goes back to the photo.
        signal.offer("me", profile(accent = null))
        advanceUntilIdle()
        assertEquals(fromPhoto, hueOf(signal), 0.01f)
    }

    @Test
    fun `a gray photo or a near-black accent is violet`() = runTest {
        val gray = signal(signedIn(profile(accent = null, avatar = AvatarFixtures.url("zebra-mono"))))
        gray.start()
        advanceUntilIdle()
        assertEquals(SignalHue.Violet, gray.hue.value)

        val dark = signal(signedIn(profile(accent = 0x202225u)))
        dark.start()
        advanceUntilIdle()
        assertEquals(SignalHue.Violet, dark.hue.value)
    }

    @Test
    fun `a photo that cannot load keeps the current color and is tried again`() = runTest {
        val preferences = AppPreferences(context)
        val signal = signal(signedIn(profile(accent = null)), preferences, avatars = { null })
        signal.start()
        advanceUntilIdle()
        assertEquals(SignalHue.Violet, signal.hue.value)
        // Nothing cached: the next profile offer reads the photo again.
        assertNull(preferences.personalColor)
    }

    @Test
    fun `an unreachable profile keeps the cached color`() = runTest {
        val preferences = AppPreferences(context)
        preferences.personalColor = DerivedPersonalColor("me", "accent:1abc9c", SignalHue.Turned(172f))
        val core = FakeCore().apply { session = SessionState.SignedIn(me) }
        val signal = signal(core, preferences)
        signal.start()
        advanceUntilIdle()
        assertEquals(SignalHue.Turned(172f), signal.hue.value)
    }

    @Test
    fun `a launch wears the cached color while the session is restored`() = runTest {
        val preferences = AppPreferences(context)
        preferences.personalColor = DerivedPersonalColor("me", "accent:1abc9c", SignalHue.Turned(172f))
        // The core replays Unknown until restoreSession() finishes.
        val core = FakeCore().apply {
            session = SessionState.Unknown
            onDiscordProfile = { profile(accent = 0x1ABC9Cu) }
        }
        val signal = signal(core, preferences)
        val worn = mutableListOf<SignalHue>()
        backgroundScope.launch { signal.hue.collect(worn::add) }
        signal.start()
        advanceUntilIdle()
        assertEquals(SignalHue.Turned(172f), signal.hue.value)
        assertEquals(DerivedPersonalColor("me", "accent:1abc9c", SignalHue.Turned(172f)), preferences.personalColor)

        core.publishSession(SessionState.SignedIn(me))
        advanceUntilIdle()
        assertEquals(SignalHue.Turned(172f), signal.hue.value)
        assertTrue("no violet flash: $worn", SignalHue.Violet !in worn)
    }

    @Test
    fun `signing out forgets the color`() = runTest {
        val preferences = AppPreferences(context)
        preferences.personalColor = DerivedPersonalColor("me", "accent:1abc9c", SignalHue.Turned(172f))
        val signal = signal(FakeCore(), preferences)
        signal.start()
        advanceUntilIdle()
        assertEquals(SignalHue.Violet, signal.hue.value)
        assertNull(preferences.personalColor)
    }

    @Test
    fun `another account's cached color is not worn`() = runTest {
        val preferences = AppPreferences(context)
        preferences.personalColor = DerivedPersonalColor("someone-else", "accent:1abc9c", SignalHue.Turned(172f))
        val core = FakeCore().apply { session = SessionState.SignedIn(me) }
        val signal = signal(core, preferences)
        signal.start()
        advanceUntilIdle()
        assertEquals(SignalHue.Violet, signal.hue.value)
    }

    @Test
    fun `the derived color round-trips through preferences`() {
        val preferences = AppPreferences(context)
        preferences.personalColor = DerivedPersonalColor("me", "avatar:https://x/y.png", SignalHue.Turned(41.5f))
        assertEquals(DerivedPersonalColor("me", "avatar:https://x/y.png", SignalHue.Turned(41.5f)), AppPreferences(context).personalColor)
        preferences.personalColor = DerivedPersonalColor("me", "none", SignalHue.Violet)
        assertEquals(SignalHue.Violet, AppPreferences(context).personalColor?.hue)
        assertEquals(SignalPreference.MyColor, AppPreferences(context).signalPreference.value)
    }
}
