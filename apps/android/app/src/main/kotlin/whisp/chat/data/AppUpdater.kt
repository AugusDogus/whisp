package whisp.chat.data

import android.app.Activity
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Current Google Play Flexible in-app update state. */
sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data class Available(val versionCode: Int, val autoPrompt: Boolean) : AppUpdateState
    data object Downloading : AppUpdateState
    data object Downloaded : AppUpdateState
}

/**
 * Coordinates Google Play Flexible in-app updates:
 * - checks Play on foreground for available updates or downloads that finished in the background,
 * - offers the Play sheet automatically once per new `availableVersionCode`,
 * - remembers explicit dismissals so a declined version is never auto-prompted again,
 * - still allows starting or completing the update manually from Profile.
 */
class AppUpdater(
    private val manager: AppUpdateManager,
    private val dismissedVersion: () -> Int,
    private val markDismissed: (Int) -> Unit,
) {
    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    // Each AppUpdateInfo can be passed to startUpdateFlowForResult only once.
    private var freshInfo: AppUpdateInfo? = null
    private var promptedVersion: Int = 0
    private var pendingVersion: Int? = null
    private var listenerRegistered: Boolean = false

    private val installListener = InstallStateUpdatedListener { installState ->
        when (installState.installStatus()) {
            InstallStatus.DOWNLOADED -> {
                unregisterListener()
                freshInfo = null
                _state.value = AppUpdateState.Downloaded
            }
            InstallStatus.PENDING,
            InstallStatus.DOWNLOADING,
            InstallStatus.INSTALLING -> {
                _state.value = AppUpdateState.Downloading
            }
            InstallStatus.INSTALLED -> {
                unregisterListener()
                freshInfo = null
                _state.value = AppUpdateState.Idle
            }
            InstallStatus.CANCELED,
            InstallStatus.FAILED -> {
                unregisterListener()
                freshInfo = null
                val code = pendingVersion ?: promptedVersion.takeIf { it > 0 }
                _state.value = if (code != null) {
                    AppUpdateState.Available(versionCode = code, autoPrompt = false)
                } else {
                    AppUpdateState.Idle
                }
            }
            else -> Unit
        }
    }

    /** Queries Google Play for an available update or a download that finished while backgrounded. */
    fun check() {
        runCatching {
            manager.appUpdateInfo
                .addOnSuccessListener(::applyInfo)
                .addOnFailureListener { error ->
                    // Expected on sideloaded dev builds (ERROR_APP_NOT_OWNED) or devices without Play Store.
                    Log.d(TAG, "Play in-app update check unavailable: ${error.javaClass.simpleName}")
                }
        }.onFailure { error ->
            Log.d(TAG, "Play in-app update check failed to start: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Launches Google Play's Flexible update sheet.
     * Uses the cached [AppUpdateInfo] when unconsumed, or requests a fresh one when retrying manually.
     */
    fun startUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>) {
        val cached = freshInfo
        if (cached != null) {
            freshInfo = null
            launchFlow(cached, launcher)
            return
        }
        runCatching {
            manager.appUpdateInfo
                .addOnSuccessListener { info ->
                    if (info.installStatus() == InstallStatus.DOWNLOADED) {
                        applyInfo(info)
                    } else if (info.isFlexibleAvailable()) {
                        launchFlow(info, launcher)
                    } else {
                        applyInfo(info)
                    }
                }
                .addOnFailureListener { error ->
                    Log.d(TAG, "Play in-app update refresh unavailable: ${error.javaClass.simpleName}")
                }
        }.onFailure { error ->
            Log.d(TAG, "Play in-app update refresh failed: ${error.javaClass.simpleName}")
        }
    }

    /** Handles the result from Google Play's update confirmation sheet. */
    fun onPromptResult(resultCode: Int) {
        val code = pendingVersion
        pendingVersion = null
        if (resultCode == Activity.RESULT_OK) {
            if (_state.value !is AppUpdateState.Downloaded) {
                _state.value = AppUpdateState.Downloading
            }
            return
        }
        unregisterListener()
        if (code != null && resultCode == Activity.RESULT_CANCELED && code > dismissedVersion()) {
            markDismissed(code)
        }
        _state.value = if (code != null) {
            AppUpdateState.Available(versionCode = code, autoPrompt = false)
        } else {
            AppUpdateState.Idle
        }
    }

    /** Triggers Google Play to install the downloaded update and restart the app. */
    fun completeUpdate() {
        runCatching {
            manager.completeUpdate()
                .addOnFailureListener { error ->
                    Log.d(TAG, "Play in-app update completion failed: ${error.javaClass.simpleName}")
                }
        }.onFailure { error ->
            Log.d(TAG, "Play in-app update completion threw: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Launches Google Play's Immediate (blocking) update flow when available.
     * Calls [onFallback] when Play Immediate updates are unavailable (sideloaded builds,
     * Play Store cache lag, or devices without Play Store) so the caller can open the
     * Play Store listing URL directly.
     */
    fun startImmediateUpdate(
        launcher: ActivityResultLauncher<IntentSenderRequest>,
        onFallback: () -> Unit,
    ) {
        runCatching {
            manager.appUpdateInfo
                .addOnSuccessListener { info ->
                    val available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE ||
                        info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS
                    if (available && info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                        val started = runCatching {
                            manager.startUpdateFlowForResult(
                                info,
                                launcher,
                                AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE),
                            )
                        }.onFailure { error ->
                            Log.d(TAG, "Play immediate update launch failed: ${error.javaClass.simpleName}")
                        }.getOrDefault(false)
                        if (!started) onFallback()
                    } else {
                        onFallback()
                    }
                }
                .addOnFailureListener { error ->
                    Log.d(TAG, "Play immediate update check unavailable: ${error.javaClass.simpleName}")
                    onFallback()
                }
        }.onFailure { error ->
            Log.d(TAG, "Play immediate update failed to start: ${error.javaClass.simpleName}")
            onFallback()
        }
    }

    private fun applyInfo(info: AppUpdateInfo) {
        if (pendingVersion != null) return
        when {
            info.installStatus() == InstallStatus.DOWNLOADED -> {
                unregisterListener()
                freshInfo = null
                _state.value = AppUpdateState.Downloaded
            }
            info.installStatus() in IN_PROGRESS_STATUSES -> {
                registerListener()
                freshInfo = null
                _state.value = AppUpdateState.Downloading
            }
            info.isFlexibleAvailable() -> {
                val code = info.availableVersionCode()
                freshInfo = info
                val shouldAutoPrompt = code > dismissedVersion() && code != promptedVersion
                _state.value = AppUpdateState.Available(versionCode = code, autoPrompt = shouldAutoPrompt)
            }
            else -> {
                unregisterListener()
                freshInfo = null
                _state.value = AppUpdateState.Idle
            }
        }
    }

    private fun launchFlow(info: AppUpdateInfo, launcher: ActivityResultLauncher<IntentSenderRequest>) {
        val code = info.availableVersionCode()
        promptedVersion = code
        pendingVersion = code
        _state.value = AppUpdateState.Available(versionCode = code, autoPrompt = false)
        registerListener()
        val started = runCatching {
            manager.startUpdateFlowForResult(
                info,
                launcher,
                AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE),
            )
        }.onFailure { error ->
            Log.d(TAG, "Play in-app update flow launch failed: ${error.javaClass.simpleName}")
        }.getOrDefault(false)
        if (!started) {
            pendingVersion = null
            unregisterListener()
        }
    }

    private fun registerListener() {
        if (listenerRegistered) return
        listenerRegistered = true
        manager.registerListener(installListener)
    }

    private fun unregisterListener() {
        if (!listenerRegistered) return
        listenerRegistered = false
        manager.unregisterListener(installListener)
    }

    private fun AppUpdateInfo.isFlexibleAvailable(): Boolean =
        updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE &&
            isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)

    private companion object {
        const val TAG = "AppUpdater"
        val IN_PROGRESS_STATUSES = setOf(
            InstallStatus.PENDING,
            InstallStatus.DOWNLOADING,
            InstallStatus.INSTALLING,
        )
    }
}
