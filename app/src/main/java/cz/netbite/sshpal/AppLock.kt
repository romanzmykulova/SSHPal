package cz.netbite.sshpal

import android.content.Context
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Asks for the fingerprint or the phone's PIN when the app is opened or comes back after a while. */
class AppLock(private val settings: Settings) {
    private val _locked = MutableStateFlow(settings.state.value.lock)
    val locked: StateFlow<Boolean> = _locked.asStateFlow()
    private var leftAt = 0L

    fun onLeave() {
        leftAt = SystemClock.elapsedRealtime()
    }

    fun onReturn() {
        if (settings.state.value.lock && leftAt != 0L && SystemClock.elapsedRealtime() - leftAt > GRACE) _locked.value = true
    }

    /** Runs [onSuccess] after the person proved it is them; a phone without any screen lock cannot ask. */
    fun ask(activity: FragmentActivity, title: String, onSuccess: () -> Unit) {
        if (!available(activity)) return onSuccess()
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = onSuccess()
            },
        )
        prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle(title).setAllowedAuthenticators(METHODS).build())
    }

    fun unlock(activity: FragmentActivity, title: String) = ask(activity, title) {
        leftAt = 0
        _locked.value = false
    }

    companion object {
        /** Long enough to fetch a code from another app, short enough for a phone left on a table. */
        private const val GRACE = 3 * 60_000L
        private const val METHODS = BIOMETRIC_WEAK or DEVICE_CREDENTIAL

        fun available(context: Context): Boolean =
            BiometricManager.from(context).canAuthenticate(METHODS) == BiometricManager.BIOMETRIC_SUCCESS
    }
}
