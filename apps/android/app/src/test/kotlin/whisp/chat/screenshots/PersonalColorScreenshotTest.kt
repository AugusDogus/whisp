package whisp.chat.screenshots

import android.app.Application
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.asImage
import coil3.memory.MemoryCache
import coil3.test.FakeImageLoaderEngine
import com.github.takahirom.roborazzi.captureRoboImage
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import whisp.chat.core.FriendHistoryEntry
import whisp.chat.core.FriendHistoryPage
import whisp.chat.core.HistoryFilter
import whisp.chat.feature.friends.FriendHistoryContent
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import whisp.chat.core.Account
import whisp.chat.core.DiscordCosmetics
import whisp.chat.core.DiscordProfile
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupMemberAvatar
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.PendingSendState
import whisp.chat.core.SafetyStatus
import whisp.chat.feature.camera.CameraActions
import whisp.chat.feature.camera.CameraAvailability
import whisp.chat.feature.camera.CameraScreen
import whisp.chat.feature.camera.CaptureStage
import whisp.chat.feature.camera.FakeViewfinder
import whisp.chat.feature.camera.FlashMode
import whisp.chat.feature.camera.Hearth
import whisp.chat.feature.camera.HearthFace
import whisp.chat.feature.camera.Lens
import whisp.chat.feature.camera.ShutterState
import whisp.chat.feature.camera.ZoomState
import whisp.chat.feature.friends.FriendsActions
import whisp.chat.feature.friends.FriendsScreen
import whisp.chat.feature.friends.FriendsUiState
import whisp.chat.feature.groups.Load
import whisp.chat.feature.profile.BuildInfo
import whisp.chat.feature.profile.ProfileNavigation
import whisp.chat.feature.profile.ProfileScreen
import whisp.chat.feature.profile.ProfileStats
import whisp.chat.feature.profile.ProfileUiState
import whisp.chat.feature.send.SendTarget
import whisp.chat.testing.AvatarFixtures
import whisp.chat.ui.app.ChromeMode
import whisp.chat.ui.app.NavigationShell
import whisp.chat.ui.app.TopLevel
import whisp.chat.ui.theme.AvatarColor
import whisp.chat.ui.theme.PersonalColor
import whisp.chat.ui.theme.SignalColor
import whisp.chat.ui.theme.SignalHue
import whisp.chat.ui.theme.WhispTheme

/**
 * The signal in the signed-in person's own color, for four people: a Discord
 * accent (teal), no accent and a colorful photo (the parrot's red-orange), no
 * accent and a black and white photo (violet), and a near-black accent
 * (violet: a gray accent does not fall through to the photo). Each hue comes
 * from the production path: [PersonalColor] and [AvatarColor] over the
 * fixture photo. Friends' faces are real photos through a fake image loader.
 */
@OptIn(DelicateCoilApi::class)
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi", application = Application::class)
class PersonalColorScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    /** A signed-in person: their Discord accent and their own photo. */
    enum class Me(val slug: String, val displayName: String, val photo: String, val accent: UInt?) {
        Teal("teal", "Mara", "eagle", 0x1ABC9Cu),
        Avatar("avatar", "Augie", "parrot", null),
        Gray("gray", "Jules", "zebra-mono", null),
        Dark("dark", "Sol", "guitar", 0x202225u),
        ;

        val account: Account get() = Account("me", displayName, AvatarFixtures.url(photo), displayName.lowercase())

        val hue: SignalHue
            get() = when (val color = PersonalColor.of(accent, AvatarFixtures.url(photo))) {
                is PersonalColor.Accent -> color.hue
                is PersonalColor.Avatar -> color.hue(AvatarColor.of(AvatarFixtures.bitmap(photo)))
                PersonalColor.None -> SignalHue.Violet
            }
    }

    @Before
    fun photos() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val images = AvatarFixtures.Names.associate { AvatarFixtures.url(it) to AvatarFixtures.bitmap(it).asImage() }
        val engine = images.entries.fold(FakeImageLoaderEngine.Builder()) { builder, (url, image) ->
            builder.intercept({ it == url }, image)
        }.build()
        val loader = ImageLoader.Builder(context).components { add(engine) }.build()
        // In memory first, so every face draws its photo on the first frame.
        images.forEach { (url, image) -> loader.memoryCache?.set(MemoryCache.Key(url), MemoryCache.Value(image)) }
        SingletonImageLoader.setUnsafe(loader)
    }

    @After
    fun reset() = SingletonImageLoader.reset()

    private fun capture(me: Me, screen: String, dark: Boolean = false, content: @Composable () -> Unit) {
        compose.setContent {
            WhispTheme(darkTheme = dark, dynamicColor = false, reduceMotion = true, signal = SignalColor.Personal(me.hue)) { content() }
        }
        compose.onRoot().captureRoboImage("src/test/screenshots/personal_${me.slug}_$screen.png", ScreenshotOptions.compare)
    }

    @Composable
    private fun Shell(me: Me, selected: TopLevel, chrome: ChromeMode = ChromeMode.Docked, content: @Composable () -> Unit) {
        NavigationShell(
            selected = selected, chrome = chrome, unreadCount = Rail.totalUnread, account = me.account,
            onSelect = {}, overMedia = { if (selected == TopLevel.Camera) 1f else 0f }, content = content,
        )
    }

    private fun friendsLight(me: Me) = capture(me, "friends_light") {
        Shell(me, TopLevel.Friends) { FriendsScreen(Rail, me.account, SnackbarHostState(), FriendsActions(), now = Now) }
    }

    private fun friendsDark(me: Me) = capture(me, "friends_dark", dark = true) {
        Shell(me, TopLevel.Friends) { FriendsScreen(Rail, me.account, SnackbarHostState(), FriendsActions(), now = Now) }
    }

    private fun profileLight(me: Me) = capture(me, "profile_light") {
        Shell(me, TopLevel.Profile) {
            ProfileScreen(
                state = ProfileUiState(
                    profile = Load.Loaded(
                        DiscordProfile(
                            me.displayName, me.displayName.lowercase(), AvatarFixtures.url(me.photo),
                            DiscordCosmetics(
                                bannerUrl = null,
                                accentColor = me.accent,
                                avatarDecorationUrl = null,
                                guildTag = null,
                                nameplateUrl = null,
                                badges = listOf("Active Developer", "HypeSquad Balance"),
                                lastSyncedAt = Now,
                            ),
                            needsRefresh = false,
                        ),
                    ),
                    safety = SafetyStatus.Allowed,
                    stats = ProfileStats(friends = People.size, groups = Rail.groups.size, bestStreak = 41),
                ),
                account = me.account,
                build = BuildInfo("0.3.0 (1)", "0.1.0", "whisp.chat.dev", "http://10.0.2.2:3000", true, false, null, "2026-09-21.1", true),
                snackbarHostState = SnackbarHostState(),
                navigation = ProfileNavigation({}, {}, {}, {}, {}),
                onRefresh = {}, onAcceptTerms = {}, onSignOut = {}, onOpenUrl = {},
            )
        }
    }

    /** Aimed at maya: the target ring, the hearth's faces and the Friends badge wear the signal. */
    private fun camera(me: Me) = capture(me, "camera") {
        Shell(me, TopLevel.Camera, chrome = ChromeMode.Paged) {
            CameraScreen(
                stage = CaptureStage.Viewfinder,
                account = me.account,
                target = SendTarget.Friend("u10", "maya"),
                hearth = Hearth(
                    count = Rail.totalUnread,
                    faces = listOf(
                        HearthFace("u10", "maya", AvatarFixtures.url("lotus")),
                        HearthFace("u11", "theo", AvatarFixtures.url("owl")),
                        HearthFace("u9", "riley", AvatarFixtures.url("leaf")),
                    ),
                ),
                lens = Lens.Back,
                flash = FlashMode.Off,
                availability = CameraAvailability.Ready,
                shutter = ShutterState.Idle,
                snackbarHostState = SnackbarHostState(),
                actions = CameraActions(),
                viewfinder = { FakeViewfinder() },
                zoom = ZoomState(1f, 0.5f, 10f),
            )
        }
    }

    @Test fun tealFriendsLight() = friendsLight(Me.Teal)
    @Test fun tealFriendsDark() = friendsDark(Me.Teal)
    @Test fun tealProfileLight() = profileLight(Me.Teal)
    @Test fun tealCamera() = camera(Me.Teal)

    @Test fun avatarFriendsLight() = friendsLight(Me.Avatar)
    @Test fun avatarFriendsDark() = friendsDark(Me.Avatar)
    @Test fun avatarProfileLight() = profileLight(Me.Avatar)
    @Test fun avatarCamera() = camera(Me.Avatar)

    @Test fun grayFriendsLight() = friendsLight(Me.Gray)
    @Test fun grayFriendsDark() = friendsDark(Me.Gray)
    @Test fun grayProfileLight() = profileLight(Me.Gray)
    @Test fun grayCamera() = camera(Me.Gray)

    @Test fun darkFriendsLight() = friendsLight(Me.Dark)
    @Test fun darkFriendsDark() = friendsDark(Me.Dark)
    @Test fun darkProfileLight() = profileLight(Me.Dark)
    @Test fun darkCamera() = camera(Me.Dark)

    @Test fun friendHistoryLight() = history("history_light", false, HistoryFilter.ALL)
    @Test fun friendHistoryDark() {
        history("history_dark", true, HistoryFilter.ALL)
        compose.onNode(hasText("You") and hasText("Unopened")).performClick()
        compose.onRoot().captureRoboImage("src/test/screenshots/personal_gray_history_expanded.png", ScreenshotOptions.compare)
    }
    @Test fun friendHistorySent() = history("history_sent", true, HistoryFilter.SENT)
    @Test fun friendHistoryReceived() = history("history_received", false, HistoryFilter.RECEIVED)

    @Test fun historyBehindSendButton() {
        val today = LocalDate.of(2026, 12, 5)
        val latest = today.atTime(0, 17).atZone(ZoneId.systemDefault()).toInstant()
        val rows = List(40) { i ->
            val sent = latest.minusSeconds(i * 60L)
            FriendHistoryEntry("sample-$i", i % 2 == 0, sent, sent)
        }
        compose.setContent {
            WhispTheme(darkTheme = true, dynamicColor = false, reduceMotion = true) {
                FriendHistoryContent(
                    People.first(), FriendHistoryPage(20u, 20u, rows, null),
                    filter = HistoryFilter.ALL, onSelect = {}, today = today,
                    loading = false, error = null, onNext = {}, onSend = {},
                )
            }
        }
        // Center the day divider behind Send so sharp text bleeding through the blur is visible.
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(18)
            .performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                check(scroll(0f, with(compose.density) { 30.dp.toPx() }))
            }
        compose.onRoot().captureRoboImage("src/test/screenshots/history_scrolled.png", ScreenshotOptions.compare)
        // Sample the divider in the empty leading padding. A flat fill loses it
        // completely, while an unblurred divider leaves a narrow, high-contrast line.
        val pixels = compose.onNodeWithText("Send whisp").captureToImage().toPixelMap()
        val x = with(compose.density) { 12.dp.roundToPx() }
        val strip = (pixels.height / 3..2 * pixels.height / 3).map { y -> pixels[x, y].red }
        val contrast = strip.max() - strip.min()
        assertTrue("Expected a soft divider behind Send, got contrast $contrast", contrast in 0.01f..0.04f)
    }

    private fun history(name: String, dark: Boolean, filter: HistoryFilter) = capture(Me.Gray, name, dark) {
        val today = LocalDate.of(2026, 12, 5)
        val start = today.atStartOfDay(ZoneId.systemDefault()).toInstant()
        fun entry(minute: Int, sent: Boolean, opened: Int?, kind: MediaKind = MediaKind.PHOTO) = FriendHistoryEntry(
            minute.toString(), sent, start.plusSeconds(minute * 60L), opened?.let { start.plusSeconds(it * 60L) }, kind,
        )
        val entries = listOf(
            entry(702, false, null, MediaKind.VIDEO), entry(694, true, 697, MediaKind.VIDEO), entry(693, true, 693),
            entry(609, false, 609, MediaKind.VIDEO), entry(544, true, null, MediaKind.VIDEO),
            entry(-115, true, 487), entry(-134, false, -118), entry(-327, true, -321), entry(-339, false, -331),
        )
        val visible = entries.filter { filter == HistoryFilter.ALL || it.sentByMe == (filter == HistoryFilter.SENT) }
        FriendHistoryContent(
            People.first().copy(name = "Maya Chen"), FriendHistoryPage(142u, 128u, visible, null),
            filter = filter, onSelect = {},
            loading = false, error = null, onNext = {}, today = today, onSend = {},
        )
    }

    private companion object {
        val Now: Instant = Instant.parse("2026-12-05T12:00:00Z")

        val People = listOf(
            Friend(
                "u10", "maya", AvatarFixtures.url("lotus"), 41u,
                unreadCount = 3u,
                activity = FriendActivity.Received(MediaKind.PHOTO, Now.minusSeconds(120), unread = true),
            ),
            Friend(
                "u11", "theo", AvatarFixtures.url("owl"), 5u,
                unreadCount = 1u,
                activity = FriendActivity.Received(MediaKind.VIDEO, Now.minusSeconds(600), unread = true),
            ),
            Friend(
                "u12", "june", AvatarFixtures.url("sunflower"), 12u,
                activity = FriendActivity.Sent(MediaKind.PHOTO, Now.minusSeconds(60), opened = false),
            ),
            Friend(
                "u9", "riley", AvatarFixtures.url("leaf"), 9u,
                activity = FriendActivity.Received(MediaKind.PHOTO, Now.minusSeconds(4_000), unread = false),
            ),
            Friend(
                "u13", "nova", AvatarFixtures.url("snowflake"), 0u,
                activity = FriendActivity.Sending(MediaKind.PHOTO, PendingSendState.UPLOADING),
            ),
            Friend("u14", "ivy", AvatarFixtures.url("earth"), 3u),
            Friend("u15", "kai", null, 0u),
        )

        val Rail = FriendsUiState(
            friends = People,
            groups = listOf(
                GroupSummary(
                    "g1", "climbing crew", 4u,
                    listOf(
                        GroupMemberAvatar("u10", AvatarFixtures.url("lotus"), "maya"),
                        GroupMemberAvatar("u11", AvatarFixtures.url("owl"), "theo"),
                        GroupMemberAvatar("u9", AvatarFixtures.url("leaf"), "riley"),
                    ),
                    Now.minusSeconds(300), lastSentByMe = false, unreadCount = 2u,
                ),
            ),
            inbox = listOf(
                InboxItem("d1", "m1", "u10", "maya", Now.minusSeconds(240), MediaKind.PHOTO),
                InboxItem("d2", "m2", "u10", "maya", Now.minusSeconds(180), MediaKind.PHOTO),
                InboxItem("d3", "m3", "u10", "maya", Now.minusSeconds(120), MediaKind.PHOTO),
                InboxItem("d4", "m4", "u11", "theo", Now.minusSeconds(600), MediaKind.VIDEO),
            ),
            requestCount = 2,
            loading = false,
        )
    }
}
