package whisp.chat.migration

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import whisp.chat.core.LegacyAccountFailure
import whisp.chat.core.LegacyAccountResult
import whisp.chat.core.LegacyImportFailure
import whisp.chat.core.LegacyImportOutcome
import whisp.chat.core.LegacySessionImport

/**
 * What the Expo import has to tell the person (docs/native/migration.md, "Outcomes
 * for the UI"). Only the import launch reports them: later launches verify or finish,
 * and say nothing. Keep in sync with the iOS `MigrationNotice`.
 */
sealed interface MigrationNotice {
    /** The Expo sign-in expired or could not be read. Shown while signed out. */
    data object SignInAgain : MigrationNotice

    /**
     * [userId]'s Expo encryption identity could not be carried over, for good: whisps
     * sent to it before the update can't be opened here. Shown while that account is signed in.
     */
    data class OlderWhispsLocked(val userId: String) : MigrationNotice

    /** The import stopped on a storage failure; it runs again on the next launch. */
    data object RestartToFinish : MigrationNotice

    companion object {
        /**
         * The notices for one import outcome, in display order. An `UnreadableKey`
         * account is read again on the next launch, so it is not final and says
         * nothing yet. A signed-out Expo app needs no "again".
         */
        fun from(outcome: LegacyImportOutcome?): List<MigrationNotice> = when (outcome) {
            is LegacyImportOutcome.Imported -> buildList {
                when (outcome.report.session) {
                    LegacySessionImport.Expired, LegacySessionImport.Unreadable -> add(SignInAgain)
                    is LegacySessionImport.Imported, LegacySessionImport.KeptNative, LegacySessionImport.SignedOut -> Unit
                }
                for (account in outcome.report.accounts) {
                    val result = account.result
                    if (result is LegacyAccountResult.Failed && result.reason != LegacyAccountFailure.UNREADABLE_KEY) {
                        add(OlderWhispsLocked(account.userId))
                    }
                }
            }
            is LegacyImportOutcome.Failed -> when (outcome.reason) {
                is LegacyImportFailure.Storage -> listOf(RestartToFinish)
                // Signing in again recovers; encryption recovery creates a new device.
                is LegacyImportFailure.VerificationFailed -> emptyList()
            }
            null, LegacyImportOutcome.NothingToImport, LegacyImportOutcome.Locked,
            is LegacyImportOutcome.Verified, is LegacyImportOutcome.Finished,
            -> emptyList()
        }

        /** For the sign-in screen. */
        fun signedOut(notices: List<MigrationNotice>): List<MigrationNotice> =
            notices.filter { it == SignInAgain || it == RestartToFinish }

        /** For [accountId]'s friends list. */
        fun signedIn(notices: List<MigrationNotice>, accountId: String): List<MigrationNotice> = notices.filter { notice ->
            when (notice) {
                RestartToFinish -> true
                is OlderWhispsLocked -> notice.userId == accountId
                SignInAgain -> false
            }
        }
    }
}

/** The import's notices for this process, minus the ones the person dismissed. */
class MigrationNotices(outcome: StateFlow<LegacyImportOutcome?>) {
    private val dismissed = MutableStateFlow(emptySet<MigrationNotice>())

    val notices: Flow<List<MigrationNotice>> = combine(outcome, dismissed) { current, hidden ->
        MigrationNotice.from(current).filterNot { it in hidden }
    }

    /** Also called with [MigrationNotice.SignInAgain] once someone signed in. */
    fun dismiss(notice: MigrationNotice) = dismissed.update { it + notice }
}
