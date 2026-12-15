package whisp.chat.data

import android.graphics.Bitmap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import whisp.chat.core.Account
import whisp.chat.core.DiscordProfile
import whisp.chat.core.SessionState
import whisp.chat.core.WhispCoreInterface
import whisp.chat.ui.theme.AvatarColor
import whisp.chat.ui.theme.PersonalColor
import whisp.chat.ui.theme.SignalHue

/** Where the signal takes its hue, as stored. "Match my wallpaper" is kept for a future setting. */
enum class SignalPreference(val key: String) {
    /** The signed-in person's own color ([PersonalColor]). The default. */
    MyColor("personal"),

    /** "Match my wallpaper": the Material You accent. */
    MatchWallpaper("wallpaper"),
    ;

    companion object {
        fun of(key: String?): SignalPreference = entries.firstOrNull { it.key == key } ?: MyColor
    }
}

/** A personal color as derived: whose, from what ([PersonalColor.key]), and the hue it gave. */
data class DerivedPersonalColor(val userId: String, val key: String, val hue: SignalHue) {
    fun encode(): String = listOf(userId, key, hue.encode()).joinToString(SEPARATOR)

    companion object {
        private const val SEPARATOR = "\n"
        private const val VIOLET = "violet"

        private fun SignalHue.encode(): String = when (this) {
            SignalHue.Violet -> VIOLET
            is SignalHue.Turned -> hue.toString()
        }

        /** Null for anything this version did not write; the color is then derived again. */
        fun decode(text: String): DerivedPersonalColor? {
            val parts = text.split(SEPARATOR)
            if (parts.size != 3) return null
            val hue = if (parts[2] == VIOLET) SignalHue.Violet else parts[2].toFloatOrNull()?.let(SignalHue::Turned) ?: return null
            return DerivedPersonalColor(parts[0], parts[1], hue)
        }
    }
}

/**
 * The signed-in person's signal hue (spec 2.2), the one color everyone's
 * signal wears on this phone. Derived from their profile once and kept in
 * [AppPreferences], so a launch paints it at once; derived again only when
 * the accent or avatar it came from changes (the profile is read at sign-in
 * and on every session update, and Profile offers each load and refresh).
 * Violet while signed out, and until the first derivation finishes.
 */
class PersonalSignal(
    private val core: WhispCoreInterface,
    private val preferences: AppPreferences,
    private val scope: CoroutineScope,
    /** Reads a profile photo for its dominant color; null when it cannot be loaded right now. */
    private val loadAvatar: suspend (url: String) -> Bitmap?,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    /** Starts loading the profile banner into the image cache, so Profile shows it at once. */
    private val warmBanner: (url: String) -> Unit = {},
) {
    // Before the session is restored: the last account's color, usually the same account.
    private val _hue = MutableStateFlow(preferences.personalColor?.hue ?: SignalHue.Violet)
    val hue: StateFlow<SignalHue> = _hue.asStateFlow()

    private val derivation = Mutex()

    @Volatile
    private var signedInId: String? = null

    fun start() {
        scope.launch {
            core.sessionStates()
                // Unknown is the core before restoreSession(): not a sign-out, so the cached color stays.
                .filter { it !is SessionState.Unknown }
                .map { (it as? SessionState.SignedIn)?.account }
                .distinctUntilChanged()
                .collectLatest { account -> if (account == null) signedOut() else signedIn(account) }
        }
    }

    /** A profile Profile loaded or refreshed: derive again if its accent or avatar changed. */
    fun offer(userId: String, profile: DiscordProfile) {
        scope.launch { derive(userId, profile.personalColor(null)) }
    }

    private suspend fun signedIn(account: Account) {
        signedInId = account.id
        _hue.value = preferences.personalColor?.takeIf { it.userId == account.id }?.hue ?: SignalHue.Violet
        // The accent only comes with the saved profile. Unreachable: keep the
        // cached color (or violet); the next session update or Profile visit tries again.
        val outcome = CoreOutcome.of("discordProfile") { core.discordProfile(account.id) }
        if (outcome is CoreOutcome.Success) {
            outcome.value.cosmetics?.bannerUrl?.let(warmBanner)
            derive(account.id, outcome.value.personalColor(account.imageUrl))
        }
    }

    private fun signedOut() {
        signedInId = null
        preferences.personalColor = null
        _hue.value = SignalHue.Violet
    }

    private suspend fun derive(userId: String, source: PersonalColor) = derivation.withLock {
        val known = preferences.personalColor
        val hue = if (known != null && known.userId == userId && known.key == source.key) {
            known.hue
        } else {
            when (source) {
                is PersonalColor.Accent -> source.hue
                is PersonalColor.Avatar -> {
                    // A photo that cannot be read now keeps the current color; it is tried again next time.
                    val photo = loadAvatar(source.url) ?: return@withLock
                    source.hue(withContext(compute) { AvatarColor.of(photo) })
                }
                PersonalColor.None -> SignalHue.Violet
            }
        }
        // Signed out or another account since: this color is no one's now.
        if (signedInId != userId) return@withLock
        preferences.personalColor = DerivedPersonalColor(userId, source.key, hue)
        _hue.value = hue
    }

    private fun DiscordProfile.personalColor(fallbackAvatar: String?): PersonalColor =
        PersonalColor.of(cosmetics?.accentColor, avatarUrl ?: fallbackAvatar)
}
