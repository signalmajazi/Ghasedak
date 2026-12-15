package ir.ghasedak.app.security

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

/** Thin wrapper around [BiometricPrompt] so the UI only deals with results. */
object BiometricAuth {

    private const val AUTHENTICATORS = BiometricManager.Authenticators.BIOMETRIC_WEAK

    /** True when this phone has a usable fingerprint (or other biometric) enrolled. */
    fun canUse(context: Context): Boolean {
        val manager = runCatching { BiometricManager.from(context) }.getOrNull() ?: return false
        return runCatching { manager.canAuthenticate(AUTHENTICATORS) }
            .getOrDefault(BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    fun prompt(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        negativeText: String = "ورود با رمز",
        onSuccess: () -> Unit,
        onError: (Int, CharSequence) -> Unit
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt(
            activity,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errorCode, errString)
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(AUTHENTICATORS)
            .setNegativeButtonText(negativeText)
            .setConfirmationRequired(false)
            .build()
        runCatching { prompt.authenticate(info) }
    }
}
