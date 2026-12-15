package ir.ghasedak.app.security

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** What the lock screen and settings need to know. */
data class LockState(
    val enabled: Boolean = false,
    val biometricEnabled: Boolean = true,
    /** 0 locks as soon as the app leaves the screen; otherwise seconds of grace. */
    val timeoutSeconds: Int = 0
)

sealed class PinResult {
    object Ok : PinResult()
    data class Wrong(val attemptsLeft: Int) : PinResult()
    data class Blocked(val until: Long) : PinResult()
}

/**
 * App lock: a 4 digit PIN plus an optional fingerprint.
 *
 * The PIN itself is never stored: a random salt and a PBKDF2-HMAC-SHA256
 * hash live in private preferences. Guessing is rate limited, and the
 * lockout is persisted so closing and reopening the app does not reset it.
 */
class AppLock(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(readState())
    val state: StateFlow<LockState> = _state.asStateFlow()

    private fun readState(): LockState = LockState(
        enabled = !prefs.getString(KEY_HASH, null).isNullOrBlank(),
        biometricEnabled = prefs.getBoolean(KEY_BIOMETRIC, true),
        timeoutSeconds = prefs.getInt(KEY_TIMEOUT, 0)
    )

    fun isEnabled(): Boolean = _state.value.enabled
    fun timeoutSeconds(): Int = _state.value.timeoutSeconds

    fun setPin(pin: String): Boolean {
        if (pin.length != PIN_LENGTH || pin.any { it !in '0'..'9' }) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = derive(pin, salt)
        prefs.edit()
            .putString(KEY_SALT, b64(salt))
            .putString(KEY_HASH, b64(hash))
            .remove(KEY_FAILS)
            .remove(KEY_BLOCKED_UNTIL)
            .apply()
        _state.value = readState()
        return true
    }

    /** Turns the lock off and forgets the PIN. */
    fun disable() {
        prefs.edit()
            .remove(KEY_SALT)
            .remove(KEY_HASH)
            .remove(KEY_FAILS)
            .remove(KEY_BLOCKED_UNTIL)
            .apply()
        _state.value = readState()
    }

    fun setBiometricEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_BIOMETRIC, on).apply()
        _state.value = readState()
    }

    fun setTimeoutSeconds(seconds: Int) {
        prefs.edit().putInt(KEY_TIMEOUT, seconds).apply()
        _state.value = readState()
    }

    /** Persons blocked from guessing until this moment. */
    fun blockedUntil(): Long = prefs.getLong(KEY_BLOCKED_UNTIL, 0L)

    fun verifyPin(pin: String): PinResult {
        val now = System.currentTimeMillis()
        val blocked = prefs.getLong(KEY_BLOCKED_UNTIL, 0L)
        if (blocked > now) return PinResult.Blocked(blocked)

        val salt = prefs.getString(KEY_SALT, null)?.let(::unb64)
        val expected = prefs.getString(KEY_HASH, null)?.let(::unb64)
        if (salt == null || expected == null) return PinResult.Wrong(MAX_ATTEMPTS)

        val actual = derive(pin, salt)
        if (MessageDigest.isEqual(expected, actual)) {
            prefs.edit().remove(KEY_FAILS).remove(KEY_BLOCKED_UNTIL).apply()
            return PinResult.Ok
        }

        val fails = prefs.getInt(KEY_FAILS, 0) + 1
        if (fails >= MAX_ATTEMPTS) {
            // 30s, 60s, 120s, 240s, then capped at 5 minutes.
            val step = (fails - MAX_ATTEMPTS).coerceAtMost(4)
            val wait = (BLOCK_BASE_MS shl step).coerceAtMost(BLOCK_MAX_MS)
            val until = now + wait
            prefs.edit().putInt(KEY_FAILS, fails).putLong(KEY_BLOCKED_UNTIL, until).apply()
            return PinResult.Blocked(until)
        }
        prefs.edit().putInt(KEY_FAILS, fails).apply()
        return PinResult.Wrong(MAX_ATTEMPTS - fails)
    }

    private fun derive(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, ITERATIONS, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    companion object {
        const val PIN_LENGTH = 4
        private const val MAX_ATTEMPTS = 5
        private const val BLOCK_BASE_MS = 30_000L
        private const val BLOCK_MAX_MS = 5 * 60_000L
        private const val ITERATIONS = 100_000

        private const val PREFS = "ghasedak_lock"
        private const val KEY_SALT = "pin_salt"
        private const val KEY_HASH = "pin_hash"
        private const val KEY_BIOMETRIC = "biometric"
        private const val KEY_TIMEOUT = "timeout_seconds"
        private const val KEY_FAILS = "fail_count"
        private const val KEY_BLOCKED_UNTIL = "blocked_until"
    }
}
