package whisp.chat.push

import whisp.chat.observability.Observability
import android.util.Log
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import whisp.chat.core.CoreException
import whisp.chat.core.PushRegistration
import whisp.chat.core.PushService
import whisp.chat.core.WhispCoreInterface

/** Where push registration gets what it needs; the real one wraps Firebase and app storage. */
interface PushEnvironment {
    /** False without google-services.json or an EAS project ID: push is off in this build. */
    val configured: Boolean

    /** POST_NOTIFICATIONS granted (always true below Android 13). */
    fun permitted(): Boolean

    /** The current FCM registration token, or null when Firebase cannot provide one. */
    suspend fun fcmToken(): String?

    val installationId: String
    val appId: String
    val expoProjectId: String
    var expoPushToken: String?
}

/**
 * Registers this install's FCM token through whisp-core (which exchanges it for an
 * Expo token, as `expo-notifications` does). Called on every foreground while
 * signed in, after the permission is granted, and when FCM rotates the token.
 * Registration belongs to the session, so sign-out needs no unregister.
 */
class PushRegistrar(private val core: WhispCoreInterface, private val environment: PushEnvironment) {
    private val mutex = Mutex()

    val configured: Boolean get() = environment.configured

    /** Returns the Expo token, or null when push is off, not permitted, or failed (logged). */
    suspend fun register(token: String? = null): String? = mutex.withLock {
        if (!environment.configured || !environment.permitted()) return null
        val deviceToken = token ?: environment.fcmToken() ?: return null
        val registration = PushRegistration(
            deviceToken = deviceToken,
            service = PushService.Fcm,
            installationId = environment.installationId,
            appId = environment.appId,
            expoProjectId = environment.expoProjectId,
        )
        return try {
            core.registerPushToken(registration).also { environment.expoPushToken = it }
        } catch (e: CoreException) {
            Log.w(TAG, "Push registration failed; the next foreground retries: ${e.javaClass.simpleName}")
            Observability.record(e, "register push")
            null
        }
    }

    /** Releases the registered token now (before deleting the account). Best effort. */
    suspend fun unregister(): Unit = mutex.withLock {
        val expo = environment.expoPushToken ?: return@withLock
        try {
            core.unregisterPushToken(expo)
            environment.expoPushToken = null
        } catch (e: CoreException) {
            Log.w(TAG, "Push unregister failed: ${e.javaClass.simpleName}")
            Observability.record(e, "unregister push")
        }
    }

    private companion object {
        const val TAG = "WhispPush"
    }
}
