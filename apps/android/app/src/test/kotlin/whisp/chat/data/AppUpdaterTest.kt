package whisp.chat.data

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.play.core.appupdate.testing.FakeAppUpdateManager
import com.google.android.play.core.install.model.AppUpdateType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AppUpdaterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val noopLauncher = object : ActivityResultLauncher<IntentSenderRequest>() {
        override fun launch(input: IntentSenderRequest, options: ActivityOptionsCompat?) = Unit
        override fun unregister() = Unit
        override val contract: ActivityResultContract<IntentSenderRequest, *> =
            ActivityResultContracts.StartIntentSenderForResult()
    }

    private fun idle() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun updater(fake: FakeAppUpdateManager, prefs: AppPreferences = AppPreferences(context, "updates.test")) =
        AppUpdater(
            manager = fake,
            dismissedVersion = { prefs.dismissedUpdateVersionCode },
            markDismissed = { prefs.dismissedUpdateVersionCode = it },
        )

    @Test
    fun `no available update leaves state idle`() {
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateNotAvailable()
        val updater = updater(fake)

        updater.check()
        idle()

        assertEquals(AppUpdateState.Idle, updater.state.value)
    }

    @Test
    fun `available flexible update prompts once and declining suppresses until a newer version ships`() {
        val prefs = AppPreferences(context, "updates.decline")
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateAvailable(1037, AppUpdateType.FLEXIBLE)
        val updater = updater(fake, prefs)

        updater.check()
        idle()
        assertEquals(AppUpdateState.Available(versionCode = 1037, autoPrompt = true), updater.state.value)

        updater.startUpdate(noopLauncher)
        idle()
        assertTrue(fake.isConfirmationDialogVisible)
        assertEquals(AppUpdateState.Available(versionCode = 1037, autoPrompt = false), updater.state.value)

        fake.userRejectsUpdate()
        updater.onPromptResult(Activity.RESULT_CANCELED)
        idle()
        assertEquals(1037, prefs.dismissedUpdateVersionCode)
        assertEquals(AppUpdateState.Available(versionCode = 1037, autoPrompt = false), updater.state.value)

        // Fresh launch (new AppUpdater instance) sees the same version and does not auto-prompt again.
        val relaunched = updater(fake, prefs)
        relaunched.check()
        idle()
        assertEquals(AppUpdateState.Available(versionCode = 1037, autoPrompt = false), relaunched.state.value)

        // A newer version code prompts again automatically.
        fake.setUpdateAvailable(1038, AppUpdateType.FLEXIBLE)
        relaunched.check()
        idle()
        assertEquals(AppUpdateState.Available(versionCode = 1038, autoPrompt = true), relaunched.state.value)
    }

    @Test
    fun `accepting downloads transitions to downloaded and completes update`() {
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateAvailable(1037, AppUpdateType.FLEXIBLE)
        val updater = updater(fake, AppPreferences(context, "updates.accept"))

        updater.check()
        idle()
        updater.startUpdate(noopLauncher)
        idle()
        assertTrue(fake.isConfirmationDialogVisible)

        fake.userAcceptsUpdate()
        updater.onPromptResult(Activity.RESULT_OK)
        idle()
        assertEquals(AppUpdateState.Downloading, updater.state.value)

        fake.downloadStarts()
        idle()
        assertEquals(AppUpdateState.Downloading, updater.state.value)

        fake.downloadCompletes()
        idle()
        assertEquals(AppUpdateState.Downloaded, updater.state.value)

        updater.completeUpdate()
        idle()
        assertTrue(fake.isInstallSplashScreenVisible)
    }

    @Test
    fun `foreground check picks up a download that finished while backgrounded`() {
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateAvailable(1037, AppUpdateType.FLEXIBLE)
        val prefs = AppPreferences(context, "updates.background")
        val initial = updater(fake, prefs)

        initial.check()
        idle()
        initial.startUpdate(noopLauncher)
        idle()
        fake.userAcceptsUpdate()
        initial.onPromptResult(Activity.RESULT_OK)
        fake.downloadStarts()
        fake.downloadCompletes()
        idle()

        // A recreated updater checking on foreground sees the downloaded update right away.
        val resumed = updater(fake, prefs)
        resumed.check()
        idle()
        assertEquals(AppUpdateState.Downloaded, resumed.state.value)
    }

    @Test
    fun `manual start from profile works after declining the auto-prompt`() {
        val prefs = AppPreferences(context, "updates.manual")
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateAvailable(1037, AppUpdateType.FLEXIBLE)
        val updater = updater(fake, prefs)

        updater.check()
        idle()
        updater.startUpdate(noopLauncher)
        idle()
        fake.userRejectsUpdate()
        updater.onPromptResult(Activity.RESULT_CANCELED)
        idle()
        assertFalse(fake.isConfirmationDialogVisible)

        // Manual retry fetches fresh AppUpdateInfo and opens the sheet again.
        updater.startUpdate(noopLauncher)
        idle()
        assertTrue(fake.isConfirmationDialogVisible)

        fake.userAcceptsUpdate()
        updater.onPromptResult(Activity.RESULT_OK)
        fake.downloadStarts()
        fake.downloadCompletes()
        idle()
        assertEquals(AppUpdateState.Downloaded, updater.state.value)
    }

    @Test
    fun `failed download falls back to available without auto-prompting again`() {
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateAvailable(1037, AppUpdateType.FLEXIBLE)
        val updater = updater(fake, AppPreferences(context, "updates.failed"))

        updater.check()
        idle()
        updater.startUpdate(noopLauncher)
        idle()
        fake.userAcceptsUpdate()
        updater.onPromptResult(Activity.RESULT_OK)
        fake.downloadStarts()
        fake.downloadFails()
        idle()

        assertEquals(AppUpdateState.Available(versionCode = 1037, autoPrompt = false), updater.state.value)
    }

    @Test
    fun `immediate-only update does not trigger flexible prompt`() {
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateAvailable(1037, AppUpdateType.IMMEDIATE)
        val updater = updater(fake, AppPreferences(context, "updates.immediate"))

        updater.check()
        idle()

        assertEquals(AppUpdateState.Idle, updater.state.value)
    }

    @Test
    fun `startImmediateUpdate launches Play immediate sheet when available and falls back otherwise`() {
        val fake = FakeAppUpdateManager(context)
        fake.setUpdateAvailable(1040, AppUpdateType.IMMEDIATE)
        val updater = updater(fake, AppPreferences(context, "updates.immediate.launch"))
        var fallbackCalls = 0

        updater.startImmediateUpdate(noopLauncher) { fallbackCalls += 1 }
        idle()

        assertTrue(fake.isImmediateFlowVisible)
        assertEquals(0, fallbackCalls)

        val unavailable = FakeAppUpdateManager(context).apply { setUpdateNotAvailable() }
        updater(unavailable, AppPreferences(context, "updates.immediate.fallback"))
            .startImmediateUpdate(noopLauncher) { fallbackCalls += 1 }
        idle()

        assertEquals(1, fallbackCalls)
    }
}
