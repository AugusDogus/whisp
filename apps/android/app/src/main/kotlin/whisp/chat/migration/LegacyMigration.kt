package whisp.chat.migration

import whisp.chat.observability.Observability
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import whisp.chat.core.CoreException
import whisp.chat.core.LegacyImportOutcome
import whisp.chat.core.LegacyImportStatus
import whisp.chat.core.LegacyImporterInterface

/**
 * Carries the shipping Expo app's state over on the first foreground launches after
 * the update (docs/native/migration.md). Runs before `restoreSession`. Never throws:
 * a failed import leaves the Expo copy in place and runs again on the next launch,
 * and the user can always sign in again.
 */
class LegacyMigration(
    private val importer: LegacyImporterInterface,
    private val install: LegacyInstallSource,
) {
    private val _outcome = MutableStateFlow<LegacyImportOutcome?>(null)

    /** The latest result, for the UI. Null until [run] finished once. */
    val outcome: StateFlow<LegacyImportOutcome?> = _outcome.asStateFlow()

    /**
     * Whether the Expo app had finished onboarding, so it is not shown again. Every
     * outcome with a report counts, so a crash before the app records it on the
     * import launch is caught up on the next one.
     */
    val expoOnboardingComplete: Boolean
        get() = when (val outcome = _outcome.value) {
            is LegacyImportOutcome.Imported -> outcome.report.onboardingComplete
            is LegacyImportOutcome.Verified -> outcome.report.onboardingComplete
            is LegacyImportOutcome.Finished -> outcome.report?.onboardingComplete == true
            is LegacyImportOutcome.NothingToImport, is LegacyImportOutcome.Locked, is LegacyImportOutcome.Failed, null -> false
        }

    suspend fun run() {
        try {
            val status = withContext(Dispatchers.IO) { importer.status() }
            if (status is LegacyImportStatus.Finished) {
                _outcome.value = LegacyImportOutcome.Finished(status.report)
                return
            }
            val legacy = withContext(Dispatchers.IO) { install.read() }
            val outcome = importer.run(legacy)
            if (outcome is LegacyImportOutcome.Verified) {
                withContext(Dispatchers.IO) { install.retire(outcome.retainSecureKeys.toSet()) }
                importer.finish()
            }
            _outcome.value = outcome
            log(outcome)
        } catch (e: CoreException) {
            Log.e(TAG, "Importing the previous whisp app's data failed: ${e.javaClass.simpleName}. Its data was kept; the import runs again on the next launch.")
            Observability.record(e, "legacy import")
        } catch (e: Exception) {
            // Reading the Expo stores (SharedPreferences, Keystore) failed.
            Log.e(TAG, "Reading the previous whisp app's data failed: ${e.javaClass.simpleName}. Its data was kept; the import runs again on the next launch.")
            Observability.record(e, "legacy import")
        }
    }

    private fun log(outcome: LegacyImportOutcome) {
        when (outcome) {
            is LegacyImportOutcome.Imported ->
                Log.i(TAG, "Imported ${outcome.report.accounts.size} account(s) from the previous whisp app.")
            is LegacyImportOutcome.Failed ->
                Log.e(TAG, "The import from the previous whisp app failed: ${outcome.reason.javaClass.simpleName}")
            LegacyImportOutcome.Locked ->
                Log.i(TAG, "The previous whisp app's data is locked; the import runs on the next launch.")
            else -> Unit
        }
    }

    private companion object {
        const val TAG = "WhispMigration"
    }
}
