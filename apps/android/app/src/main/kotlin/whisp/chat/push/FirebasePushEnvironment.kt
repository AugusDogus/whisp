package whisp.chat.push

import whisp.chat.observability.Observability
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.suspendCancellableCoroutine
import whisp.chat.BuildConfig
import whisp.chat.data.AppPreferences
import kotlin.coroutines.resume

/**
 * Push through Firebase Cloud Messaging. Firebase initializes itself only when the
 * build was made with a `google-services.json` (the google-services plugin turns it
 * into resources); without one, or without an EAS project ID, push stays off and
 * the rest of the app works unchanged.
 */
class FirebasePushEnvironment(private val context: Context, private val prefs: AppPreferences) : PushEnvironment {
    override val configured: Boolean
        get() = BuildConfig.EAS_PROJECT_ID.isNotEmpty() && FirebaseApp.getApps(context).isNotEmpty()

    override fun permitted(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    override suspend fun fcmToken(): String? = suspendCancellableCoroutine { continuation ->
        FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
            val token = if (task.isSuccessful) task.result else null
            if (continuation.isActive && token == null) task.exception?.let { Observability.record(it, "get FCM token") }
            if (token == null) Log.w("WhispPush", "FCM token unavailable: ${task.exception?.javaClass?.simpleName}")
            if (continuation.isActive) continuation.resume(token)
        }
    }

    override val installationId: String get() = prefs.installationId

    /** The installed package, so Expo's exchange matches the FCM credentials for it. */
    override val appId: String = BuildConfig.APPLICATION_ID

    override val expoProjectId: String = BuildConfig.EAS_PROJECT_ID

    override var expoPushToken: String?
        get() = prefs.expoPushToken
        set(value) {
            prefs.expoPushToken = value
        }
}
