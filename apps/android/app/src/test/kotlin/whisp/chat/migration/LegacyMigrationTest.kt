package whisp.chat.migration

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import whisp.chat.core.CoreException
import whisp.chat.core.LegacyImportFailure
import whisp.chat.core.LegacyImportOutcome
import whisp.chat.core.LegacyImportReport
import whisp.chat.core.LegacyImportStatus
import whisp.chat.core.LegacyImporterInterface
import whisp.chat.core.LegacyInstall
import whisp.chat.core.LegacySecureItems
import whisp.chat.core.LegacySessionImport
import whisp.chat.data.SessionBootstrapper
import whisp.chat.data.StartupState
import whisp.chat.feature.send.SendRecoveryWorker
import whisp.chat.feature.send.SendScheduler
import whisp.chat.testing.FakeCore
import whisp.chat.testing.TelemetryRule
import java.util.concurrent.TimeUnit

private class FakeImporter(
    var status: LegacyImportStatus = LegacyImportStatus.Pending,
    var outcome: LegacyImportOutcome = LegacyImportOutcome.NothingToImport,
) : LegacyImporterInterface {
    val calls = mutableListOf<String>()

    override fun status(): LegacyImportStatus = status.also { calls += "status" }

    override suspend fun run(install: LegacyInstall): LegacyImportOutcome = outcome.also { calls += "run" }

    override suspend fun finish() {
        calls += "finish"
    }
}

private class FakeInstall : LegacyInstallSource {
    val calls = mutableListOf<String>()
    var retained: Set<String>? = null

    override fun read(): LegacyInstall {
        calls += "read"
        return LegacyInstall("/documents", "/cache", null, LegacySecureItems.Read(emptyList(), emptyList()))
    }

    override fun retire(retained: Set<String>) {
        calls += "retire"
        this.retained = retained
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LegacyMigrationTest {
    @get:Rule
    val telemetry = TelemetryRule()

    private val report = LegacyImportReport(emptyList(), LegacySessionImport.SignedOut)

    @Test
    fun `a verified import retires the Expo secrets except retained keys, then finishes`() = runTest {
        val importer = FakeImporter(
            status = LegacyImportStatus.AwaitingVerification(report),
            outcome = LegacyImportOutcome.Verified(report, listOf("whisp.mls.v1.kept")),
        )
        val install = FakeInstall()
        val migration = LegacyMigration(importer, install)

        migration.run()

        assertEquals(listOf("read", "retire"), install.calls)
        assertEquals(setOf("whisp.mls.v1.kept"), install.retained)
        assertEquals(listOf("status", "run", "finish"), importer.calls)
        assertEquals(LegacyImportOutcome.Verified(report, listOf("whisp.mls.v1.kept")), migration.outcome.value)
    }

    @Test
    fun `a finished import never reads the Expo install again`() = runTest {
        val importer = FakeImporter(status = LegacyImportStatus.Finished(null))
        val install = FakeInstall()

        LegacyMigration(importer, install).run()

        assertEquals(emptyList<String>(), install.calls)
        assertEquals(listOf("status"), importer.calls)
    }

    @Test
    fun `a failed import keeps the Expo data and does not throw`() = runTest {
        val importer = FakeImporter(outcome = LegacyImportOutcome.Failed(LegacyImportFailure.VerificationFailed("user-1")))
        val install = FakeInstall()
        val migration = LegacyMigration(importer, install)

        migration.run()

        assertEquals(listOf("read"), install.calls)
        assertFalse("finish" in importer.calls)
        assertTrue(migration.outcome.value is LegacyImportOutcome.Failed)
    }

    @Test
    fun `an import that reports Expo onboarding finished skips onboarding`() = runTest {
        val onboarded = LegacyImportReport(emptyList(), LegacySessionImport.SignedOut, onboardingComplete = true)
        val outcomes = listOf(
            LegacyImportOutcome.Imported(onboarded) to LegacyImportStatus.Pending,
            LegacyImportOutcome.Verified(onboarded, emptyList()) to LegacyImportStatus.Pending,
            LegacyImportOutcome.NothingToImport to LegacyImportStatus.Finished(onboarded),
        )
        for ((outcome, status) in outcomes) {
            val migration = LegacyMigration(FakeImporter(status, outcome), FakeInstall())
            migration.run()
            assertTrue("$outcome", migration.expoOnboardingComplete)
        }
    }

    @Test
    fun `an import without the Expo onboarding flag keeps onboarding`() = runTest {
        val outcomes = listOf(
            LegacyImportOutcome.Imported(report) to LegacyImportStatus.Pending,
            LegacyImportOutcome.NothingToImport to LegacyImportStatus.Pending,
            LegacyImportOutcome.NothingToImport to LegacyImportStatus.Finished(null),
            LegacyImportOutcome.Locked to LegacyImportStatus.Pending,
        )
        for ((outcome, status) in outcomes) {
            val migration = LegacyMigration(FakeImporter(status, outcome), FakeInstall())
            migration.run()
            assertFalse("$outcome", migration.expoOnboardingComplete)
        }
        assertFalse(LegacyMigration(FakeImporter(), FakeInstall()).expoOnboardingComplete)
    }

    @Test
    fun `core errors are contained so startup continues`() = runTest {
        val importer = object : LegacyImporterInterface {
            override fun status(): LegacyImportStatus = throw CoreException.Storage("legacy import marker read", "unreadable")
            override suspend fun run(install: LegacyInstall): LegacyImportOutcome = error("unreachable")
            override suspend fun finish() = Unit
        }
        val migration = LegacyMigration(importer, FakeInstall())

        migration.run()

        assertEquals(null, migration.outcome.value)
        assertEquals(listOf("legacy import"), telemetry.actions)
        assertEquals("legacy import marker read", telemetry.records.single().data["operation"])
    }

    @Test
    fun `the import runs before the session is restored`() = runTest {
        val core = FakeCore()
        val bootstrapper = SessionBootstrapper(
            core,
            { _, _ -> },
            backgroundScope,
            beforeRestore = { core.calls += "legacyImport" },
        )

        bootstrapper.onForeground()
        bootstrapper.startup.first { it !is StartupState.Starting }

        assertEquals(listOf("legacyImport", "restoreSession"), core.calls.filter { it in setOf("legacyImport", "restoreSession") })
    }
}

class IdleWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): ListenableWorker.Result = ListenableWorker.Result.success()
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class LegacyWorkTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun workManager(): WorkManager {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        return WorkManager.getInstance(context)
    }

    /** Work the Expo app left in WorkManager's database, tagged with its worker classes. */
    private fun enqueueExpoWork(workManager: WorkManager) {
        workManager.enqueueUniquePeriodicWork(
            "whisp-send-recovery",
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequest.Builder(IdleWorker::class.java, 15, TimeUnit.MINUTES)
                .addTag("chat.whisp.mls.WhispSendRecoveryWorker")
                .setInitialDelay(1, TimeUnit.HOURS)
                .build(),
        ).result.get()
        workManager.enqueueUniqueWork(
            "whisp-send-job",
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequest.Builder(IdleWorker::class.java)
                .addTag("chat.whisp.mls.WhispSendWorker")
                .setInitialDelay(1, TimeUnit.HOURS)
                .build(),
        ).result.get()
    }

    private fun recoveryWorkers(workManager: WorkManager): List<WorkInfo> =
        workManager.getWorkInfosForUniqueWork("whisp-send-recovery").get().filter { !it.state.isFinished }

    @Test
    fun `without cancelling, the Expo recovery work blocks the native one`() {
        val workManager = workManager()
        enqueueExpoWork(workManager)

        SendScheduler(workManager).installRecovery()

        val live = recoveryWorkers(workManager)
        assertEquals(1, live.size)
        assertFalse(SendRecoveryWorker::class.java.name in live.single().tags)
    }

    @Test
    fun `cancelling Expo work lets the native recovery work install`() {
        val workManager = workManager()
        enqueueExpoWork(workManager)

        LegacyWork.cancel(workManager)
        SendScheduler(workManager).installRecovery()

        val live = recoveryWorkers(workManager)
        assertEquals(1, live.size)
        assertTrue(SendRecoveryWorker::class.java.name in live.single().tags)
        for (tag in LegacyWork.workerClasses) {
            assertTrue(workManager.getWorkInfosByTag(tag).get().all { it.state == WorkInfo.State.CANCELLED })
        }
    }
}
