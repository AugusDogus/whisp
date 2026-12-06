package whisp.chat.migration

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import whisp.chat.core.Account
import whisp.chat.core.LegacyAccountFailure
import whisp.chat.core.LegacyAccountImport
import whisp.chat.core.LegacyAccountResult
import whisp.chat.core.LegacyImportFailure
import whisp.chat.core.LegacyImportOutcome
import whisp.chat.core.LegacyImportReport
import whisp.chat.core.LegacySessionImport

class MigrationNoticeTest {
    private val account = Account("user-1", "Ana", null, null)

    private fun imported(session: LegacySessionImport, vararg accounts: Pair<String, LegacyAccountResult>) =
        LegacyImportOutcome.Imported(
            LegacyImportReport(accounts.map { (id, result) -> LegacyAccountImport(id, result) }, session),
        )

    @Test
    fun `an expired or unreadable Expo sign-in asks to sign in again`() {
        assertEquals(listOf(MigrationNotice.SignInAgain), MigrationNotice.from(imported(LegacySessionImport.Expired)))
        assertEquals(listOf(MigrationNotice.SignInAgain), MigrationNotice.from(imported(LegacySessionImport.Unreadable)))
    }

    @Test
    fun `a carried-over or signed-out Expo app needs no notice`() {
        for (session in listOf(LegacySessionImport.Imported(account), LegacySessionImport.KeptNative, LegacySessionImport.SignedOut)) {
            assertEquals(emptyList<MigrationNotice>(), MigrationNotice.from(imported(session)))
        }
    }

    @Test
    fun `an identity lost for good says older whisps can't be opened, per account`() {
        val outcome = imported(
            LegacySessionImport.Imported(account),
            "user-1" to LegacyAccountResult.Failed(LegacyAccountFailure.WRONG_KEY),
            "user-2" to LegacyAccountResult.Failed(LegacyAccountFailure.MISSING_KEY),
            "user-3" to LegacyAccountResult.Failed(LegacyAccountFailure.DAMAGED_STATE),
            // Read again on the next launch: not final, so nothing yet.
            "user-4" to LegacyAccountResult.Failed(LegacyAccountFailure.UNREADABLE_KEY),
            "user-5" to LegacyAccountResult.Imported("device", 0u),
            "user-6" to LegacyAccountResult.KeptNativeDevice(null),
        )

        assertEquals(
            listOf("user-1", "user-2", "user-3").map(MigrationNotice::OlderWhispsLocked),
            MigrationNotice.from(outcome),
        )
    }

    @Test
    fun `a storage failure asks for a restart`() {
        val outcome = LegacyImportOutcome.Failed(LegacyImportFailure.Storage("copy", "disk full"))
        assertEquals(listOf(MigrationNotice.RestartToFinish), MigrationNotice.from(outcome))
    }

    @Test
    fun `later launches and other outcomes show nothing`() {
        val report = LegacyImportReport(
            listOf(LegacyAccountImport("user-1", LegacyAccountResult.Failed(LegacyAccountFailure.WRONG_KEY))),
            LegacySessionImport.Expired,
        )
        val quiet = listOf(
            null,
            LegacyImportOutcome.NothingToImport,
            LegacyImportOutcome.Locked,
            LegacyImportOutcome.Verified(report, emptyList()),
            LegacyImportOutcome.Finished(report),
            LegacyImportOutcome.Failed(LegacyImportFailure.VerificationFailed("user-1")),
        )
        for (outcome in quiet) assertEquals("$outcome", emptyList<MigrationNotice>(), MigrationNotice.from(outcome))
    }

    @Test
    fun `signed out shows sign-in and restart notices, signed in shows the account's own`() {
        val notices = listOf(
            MigrationNotice.SignInAgain,
            MigrationNotice.OlderWhispsLocked("user-1"),
            MigrationNotice.OlderWhispsLocked("user-2"),
            MigrationNotice.RestartToFinish,
        )

        assertEquals(listOf(MigrationNotice.SignInAgain, MigrationNotice.RestartToFinish), MigrationNotice.signedOut(notices))
        assertEquals(
            listOf(MigrationNotice.OlderWhispsLocked("user-1"), MigrationNotice.RestartToFinish),
            MigrationNotice.signedIn(notices, "user-1"),
        )
    }

    @Test
    fun `dismissed notices stay hidden`() = runTest {
        val outcome = MutableStateFlow<LegacyImportOutcome?>(null)
        val notices = MigrationNotices(outcome)
        assertEquals(emptyList<MigrationNotice>(), notices.notices.first())

        outcome.value = imported(LegacySessionImport.Expired, "user-1" to LegacyAccountResult.Failed(LegacyAccountFailure.WRONG_KEY))
        notices.dismiss(MigrationNotice.SignInAgain)

        assertEquals(listOf(MigrationNotice.OlderWhispsLocked("user-1")), notices.notices.first())
    }
}
