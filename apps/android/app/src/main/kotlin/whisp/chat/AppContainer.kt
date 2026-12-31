package whisp.chat

import whisp.chat.observability.Observability
import whisp.chat.migration.MigrationNotices
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import whisp.chat.core.CoreConfig
import whisp.chat.core.LegacyImportOutcome
import whisp.chat.core.LegacyImporter
import whisp.chat.core.Platform
import whisp.chat.core.TransportSecurity
import whisp.chat.core.WhispCore
import whisp.chat.core.WhispCoreInterface
import whisp.chat.dev.DemoMode
import whisp.chat.data.AuthCallbacks
import whisp.chat.data.KeystoreSecureStore
import whisp.chat.data.ListRefreshes
import whisp.chat.data.AppPreferences
import whisp.chat.data.AppUpdater
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import whisp.chat.data.PersonalSignal
import whisp.chat.data.SessionBootstrapper
import whisp.chat.ui.theme.AvatarColor
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import whisp.chat.push.FirebasePushEnvironment
import whisp.chat.push.PushRegistrar
import whisp.chat.push.NotificationOpens
import whisp.chat.core.NotificationTarget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import whisp.chat.dev.developerSignIn
import whisp.chat.feature.auth.DeveloperSignIn
import whisp.chat.feature.camera.CaptureStore
import whisp.chat.feature.send.SendNotices
import whisp.chat.feature.send.SendScheduler
import whisp.chat.feature.send.SentJobJanitor
import whisp.chat.migration.ExpoInstall
import whisp.chat.migration.LegacyWork
import whisp.chat.migration.LegacyMigration
import java.io.File

/**
 * Manual dependency graph. One per process, owned by [WhispApplication], shared by
 * activities, view models, and WorkManager workers.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    /**
     * Outlives screens: used for cleanup that must finish after a view model is
     * cleared. A failed background step is logged instead of crashing the process.
     */
    val applicationScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, error ->
            Log.e("WhispApp", "A background task failed; the app keeps running: ${error.javaClass.simpleName}")
            Observability.record(error, "background task")
        },
    )

    /** The shared Rust core. Construction validates the config and does no I/O. */
    val core: WhispCoreInterface = DemoMode.receiptCore(appContext, applicationScope)
        ?: WhispCore(coreConfig(appContext), KeystoreSecureStore(appContext))

    val authCallbacks = AuthCallbacks(BuildConfig.AUTH_CALLBACK_SCHEME)

    // All callers, including recovery workers, must queue legacy cancellation before
    // enqueuing work with the same unique name. Lazy initialization serializes them.
    val sendScheduler: SendScheduler by lazy {
        val work = WorkManager.getInstance(appContext)
        LegacyWork.cancel(work)
        SendScheduler(work)
    }

    val captures = CaptureStore(File(appContext.cacheDir, if (DemoMode.previewReceipts) "sample-captures" else "captures"))

    val preferences = if (DemoMode.previewReceipts) {
        AppPreferences(appContext, "whisp.samples").apply { completeOnboarding() }
    } else {
        AppPreferences(appContext)
    }

    val push = PushRegistrar(core, FirebasePushEnvironment(appContext, preferences))

    /** Google Play Flexible in-app updates (no-op on sideloaded builds). */
    val updates = AppUpdater(
        manager = AppUpdateManagerFactory.create(appContext),
        dismissedVersion = { preferences.dismissedUpdateVersionCode },
        markDismissed = { preferences.dismissedUpdateVersionCode = it },
    )

    /** Imports the shipping Expo app's data before the session is first restored. */
    private val legacyMigration = if (core is WhispCore) LegacyMigration(LegacyImporter(core), ExpoInstall(appContext)) else null

    /** What the import has to tell the person on this launch. */
    val migrationNotices = MigrationNotices(legacyMigration?.outcome ?: MutableStateFlow(null))

    /** List refreshes shared by the foreground follow-up and the Friends page. */
    val refreshes = ListRefreshes(core)

    val bootstrapper = SessionBootstrapper(
        core,
        sends = { jobId, start -> sendScheduler.enqueue(jobId, start) },
        applicationScope,
        registerPush = { if (!DemoMode.previewReceipts) push.register() },
        beforeRestore = {
            if (legacyMigration != null && !preferences.legacyMigrationDone) {
                legacyMigration.run()
                // Someone who finished onboarding in the Expo app is not asked again.
                if (legacyMigration.expoOnboardingComplete && !preferences.onboardingComplete.value) {
                    preferences.completeOnboarding()
                }
                if (legacyMigration.outcome.value is LegacyImportOutcome.Finished) {
                    preferences.legacyMigrationDone = true
                }
            }
        },
        refreshes = refreshes,
    )

    /** Send toasts (partial delivery, paused, failed) for the camera and friends screens. */
    val sendNotices = SendNotices(core)

    /** The signed-in person's own color, which the signal wears. */
    val personalSignal = PersonalSignal(core, preferences, applicationScope, loadAvatar = { url ->
        // Through the shared image loader (and its disk cache), small and in software for reading pixels.
        val request = ImageRequest.Builder(appContext)
            .data(url)
            .size(AvatarColor.SamplePx * 2)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .build()
        (SingletonImageLoader.get(appContext).execute(request) as? SuccessResult)?.image?.toBitmap()
    }, warmBanner = { url ->
        SingletonImageLoader.get(appContext).enqueue(ImageRequest.Builder(appContext).data(url).build())
    })

    init {
        SentJobJanitor(core).start(applicationScope)
        sendNotices.start(applicationScope)
        personalSignal.start()
    }

    val notificationOpens = NotificationOpens(core)

    private val _friendLinks = MutableStateFlow<String?>(null)

    /**
     * The username of an opened `whisp://add/<username>` link, until the signed-in
     * graph shows them. Signed out, it waits for sign-in.
     */
    val friendLinks: StateFlow<String?> = _friendLinks.asStateFlow()

    fun openNotification(target: NotificationTarget) {
        _friendLinks.value = null
        notificationOpens.open(target)
    }

    fun openFriendLink(username: String) {
        notificationOpens.cancel()
        _friendLinks.value = username
    }

    fun consumeFriendLink(username: String) {
        _friendLinks.compareAndSet(username, null)
    }

    /** Debug builds against a local backend only; always null in release builds. */
    val developerSignIn: DeveloperSignIn? = developerSignIn(core, applicationScope, BuildConfig.API_BASE_URL)
}

private fun coreConfig(context: Context): CoreConfig {
    check(BuildConfig.API_BASE_URL.isNotEmpty()) {
        "This build has no backend origin. Rebuild with -Pwhisp.release.apiBaseUrl=https://<origin>."
    }
    val appData = File(context.noBackupFilesDir, "whisp").apply { mkdirs() }
    val cache = File(context.cacheDir, "whisp").apply { mkdirs() }
    return CoreConfig(
        apiBaseUrl = BuildConfig.API_BASE_URL,
        appDataDir = appData.absolutePath,
        cacheDir = cache.absolutePath,
        platform = Platform.ANDROID,
        appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        deviceName = deviceName(),
        authCallbackScheme = BuildConfig.AUTH_CALLBACK_SCHEME,
        transportSecurity = if (BuildConfig.ALLOW_CLEARTEXT_API) {
            TransportSecurity.ALLOW_CLEARTEXT_FOR_DEVELOPMENT
        } else {
            TransportSecurity.REQUIRE_HTTPS
        },
    )
}

/**
 * The name this device registers under, shown on the account's device list. Only the
 * hardware model, as the Expo app sent: never `Settings.Global.DEVICE_NAME`, the name
 * the user gave the phone (often their own), which the server would store.
 */
internal fun deviceName(): String =
    listOf(Build.MANUFACTURER, Build.MODEL).joinToString(" ") { it.orEmpty().trim() }.trim()
        .ifEmpty { "Android device" }
