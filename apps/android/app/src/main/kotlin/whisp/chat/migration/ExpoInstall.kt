package whisp.chat.migration

import android.content.Context
import androidx.work.WorkManager
import whisp.chat.core.LegacyInstall
import whisp.chat.core.LegacySecureItems

/** Reads the Expo install for whisp-core and removes what only native code can reach. */
interface LegacyInstallSource {
    fun read(): LegacyInstall

    /** Deletes the Expo secure items except [retained], and Expo-only native stores. */
    fun retire(retained: Set<String>)
}

/**
 * Where the shipping Expo app (same application ID) kept its state on Android.
 * whisp-core imports the rest (docs/native/migration.md).
 */
class ExpoInstall(
    private val context: Context,
    private val secureStore: ExpoSecureStore = ExpoSecureStore(context),
    private val keys: ExpoKeys = AndroidKeystoreKeys,
) : LegacyInstallSource {
    /**
     * expo-file-system's `documentDirectory` is `filesDir` and `cacheDirectory` is
     * `cacheDir`. The Expo send worker uploaded in-process, so there are no receipts.
     * A secure-store read failure is passed on as `Unavailable`, so whisp-core keeps
     * the import pending (and blocks a new identity for its accounts) until a later launch.
     */
    override fun read(): LegacyInstall = LegacyInstall(
        documentDir = context.filesDir.absolutePath,
        cacheDir = context.cacheDir.absolutePath,
        sendReceiptDir = null,
        secureItems = try {
            secureStore.readAll()
        } catch (e: Exception) {
            // The class name only: Keystore messages may echo aliases or item names.
            LegacySecureItems.Unavailable("reading the previous whisp app's secure store failed (${e.javaClass.simpleName})")
        },
    )

    override fun retire(retained: Set<String>) {
        secureStore.deleteAll(retained)
        // react-native-whisp-mls `SendVault`: the send worker's config (cookie, MLS key).
        context.deleteSharedPreferences(SEND_VAULT)
        keys.delete(SEND_VAULT)
        // react-native-uploadthing-background `BackgroundUploadStore`.
        context.deleteSharedPreferences(UPLOAD_STORE)
    }

    companion object {
        const val SEND_VAULT = "whisp.native.send.v1"
        const val UPLOAD_STORE = "uploadthing_background_uploads"
    }
}

/**
 * WorkManager work the Expo app scheduled. Its worker classes no longer exist, and
 * it holds the unique names the native scheduler reuses (`whisp-send-<job>`,
 * `whisp-send-recovery`), where `KEEP` would keep the dead legacy work instead of
 * scheduling native work. WorkManager tags every request with its worker class name.
 */
object LegacyWork {
    val workerClasses = listOf(
        "chat.whisp.mls.WhispSendWorker",
        "chat.whisp.mls.WhispSendRecoveryWorker",
        "com.margelo.nitro.uploadthingbackground.UploadthingBackgroundWorker",
    )

    /**
     * Call before scheduling any native work. WorkManager runs operations in order,
     * so work enqueued after this call is never kept in favor of legacy work.
     */
    fun cancel(workManager: WorkManager) {
        for (workerClass in workerClasses) workManager.cancelAllWorkByTag(workerClass)
    }
}
