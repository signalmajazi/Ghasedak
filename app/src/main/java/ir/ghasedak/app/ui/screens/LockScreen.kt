package ir.ghasedak.app.ui.screens

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ir.ghasedak.app.R
import ir.ghasedak.app.core.Fmt
import ir.ghasedak.app.data.Core
import ir.ghasedak.app.security.AppLock
import ir.ghasedak.app.security.BiometricAuth
import ir.ghasedak.app.security.PinResult
import ir.ghasedak.app.ui.theme.LocalG
import ir.ghasedak.app.ui.theme.appBackgroundBrush
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Decides whether the app is locked right now.
 *
 * On a cold start a locked app shows the lock screen before anything else is
 * composed, so no content sits behind an overlay. While the app is alive the
 * lock follows the activity lifecycle: leaving the screen locks immediately
 * (or after the grace period the user picked) and coming back re-checks.
 */
@Composable
fun LockGate(core: Core, content: @Composable () -> Unit) {
    val lock = core.lock
    val state by lock.state.collectAsStateWithLifecycle()
    var locked by remember { mutableStateOf(state.enabled) }
    var leftAt by remember { mutableLongStateOf(0L) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(state)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    val s = latest
                    if (s.enabled) {
                        leftAt = System.currentTimeMillis()
                        if (s.timeoutSeconds == 0) locked = true
                    }
                }
                Lifecycle.Event.ON_START -> {
                    val s = latest
                    if (s.enabled && leftAt > 0L) {
                        val elapsed = System.currentTimeMillis() - leftAt
                        if (elapsed >= s.timeoutSeconds * 1000L) locked = true
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(state.enabled) {
        // Turning the lock off (after verifying the PIN) frees the screen.
        if (!state.enabled) locked = false
    }

    if (locked) {
        LockScreen(
            core = core,
            onUnlocked = {
                leftAt = 0L
                locked = false
            }
        )
    } else {
        content()
    }
}

@Composable
fun LockScreen(core: Core, onUnlocked: () -> Unit) {
    val c = LocalG.current
    val state by core.lock.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val canBiometric = remember { BiometricAuth.canUse(context) }
    val showBiometric = canBiometric && state.biometricEnabled

    BackHandler(enabled = true) { }

    Box(
        Modifier
            .fillMaxSize()
            .background(appBackgroundBrush())
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .drawBehind {
                    val center = Offset(size.width * 0.5f, size.height * 0.2f)
                    val radius = size.width * 0.9f
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(c.primary.copy(alpha = 0.18f), Color.Transparent),
                            center = center,
                            radius = radius
                        ),
                        radius = radius,
                        center = center
                    )
                }
        )
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(40.dp))
            BrandMark()
            Spacer(Modifier.height(18.dp))
            Text(
                "قاصدک قفل است",
                style = MaterialTheme.typography.headlineMedium,
                color = c.text,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (showBiometric) "رمز ۴ رقمی را وارد کن یا اثر انگشت را بزن"
                else "برای باز کردن، رمز ۴ رقمی را وارد کن",
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(26.dp))
            PinEntryBody(
                lock = core.lock,
                onVerified = onUnlocked,
                keySize = 62.dp,
                autoBiometric = true
            )
            Spacer(Modifier.height(20.dp))
            Text(
                "قفل قاصدک فقط روی همین گوشی ذخیره شده است.",
                style = MaterialTheme.typography.labelSmall,
                color = c.muted,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
        }
    }
}

@Composable
private fun BrandMark() {
    Image(
        painter = painterResource(R.drawable.ic_launcher_preview),
        contentDescription = null,
        modifier = Modifier.size(84.dp)
    )
}

/**
 * PIN dots, status line and keypad, shared by the lock screen and the PIN
 * dialogs in settings. When biometrics are usable the keypad's bottom-left
 * key becomes the fingerprint button, and [autoBiometric] opens the system
 * prompt right away.
 */
@Composable
private fun PinEntryBody(
    lock: AppLock,
    onVerified: () -> Unit,
    modifier: Modifier = Modifier,
    keySize: Dp = 58.dp,
    autoBiometric: Boolean = false,
    allowBiometric: Boolean = true
) {
    val c = LocalG.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val activity = remember(context) { context.findFragmentActivity() }

    val lockState by lock.state.collectAsStateWithLifecycle()
    val showBiometric = remember { allowBiometric && BiometricAuth.canUse(context) } &&
        lockState.biometricEnabled

    var entered by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var verifying by remember { mutableStateOf(false) }
    var shakeKey by remember { mutableIntStateOf(0) }
    var blockedUntil by remember { mutableLongStateOf(lock.blockedUntil()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val blocked = blockedUntil > now
    val secondsLeft = (((blockedUntil - now).coerceAtLeast(0L) + 999) / 1000).toInt().coerceAtLeast(1)

    LaunchedEffect(blockedUntil) {
        while (blockedUntil > System.currentTimeMillis()) {
            delay(200)
            now = System.currentTimeMillis()
        }
        if (blockedUntil != 0L) {
            blockedUntil = 0L
            error = null
        }
    }

    val shake = remember { Animatable(0f) }
    LaunchedEffect(shakeKey) {
        if (shakeKey > 0) {
            listOf(-22f, 22f, -16f, 16f, -9f, 9f, 0f).forEach { target ->
                shake.animateTo(target, tween(durationMillis = 45))
            }
        }
    }

    fun submit(pin: String) {
        if (verifying || blocked) return
        verifying = true
        error = null
        scope.launch {
            val result = withContext(Dispatchers.Default) { lock.verifyPin(pin) }
            verifying = false
            when (result) {
                is PinResult.Ok -> {
                    entered = ""
                    onVerified()
                }
                is PinResult.Wrong -> {
                    entered = ""
                    shakeKey++
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    error = Fmt.fa("رمز اشتباه است · ${result.attemptsLeft} تلاش مانده")
                }
                is PinResult.Blocked -> {
                    entered = ""
                    now = System.currentTimeMillis()
                    blockedUntil = result.until
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                }
            }
        }
    }

    fun pushDigit(digit: Char) {
        if (verifying || blocked || entered.length >= AppLock.PIN_LENGTH) return
        error = null
        val next = entered + digit
        entered = next
        if (next.length == AppLock.PIN_LENGTH) submit(next)
    }

    fun launchBiometric() {
        val act = activity ?: return
        if (!showBiometric || verifying || blockedUntil > System.currentTimeMillis()) return
        BiometricAuth.prompt(
            activity = act,
            title = "قفل قاصدک",
            subtitle = "برای باز کردن، اثر انگشت را بگذار",
            onSuccess = {
                if (lock.isEnabled()) onVerified()
            },
            onError = { code, _ ->
                when (code) {
                    BiometricPrompt.ERROR_NEGATIVE_BUTTON,
                    BiometricPrompt.ERROR_USER_CANCELED,
                    BiometricPrompt.ERROR_CANCELED -> Unit
                    BiometricPrompt.ERROR_LOCKOUT,
                    BiometricPrompt.ERROR_LOCKOUT_PERMANENT ->
                        error = "اثر انگشت موقتاً قفل است؛ رمز را وارد کن"
                }
            }
        )
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(showBiometric, autoBiometric, lifecycleOwner) {
        if (!autoBiometric || !showBiometric) return@LaunchedEffect
        // Only while the activity is in front; a prompt cannot open from the
        // background. Re-runs when the user comes back to the lock screen.
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(400)
            launchBiometric()
            awaitCancellation()
        }
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.offset { IntOffset(shake.value.dp.roundToPx(), 0) }) {
            PinDots(
                length = AppLock.PIN_LENGTH,
                filled = entered.length,
                error = error != null || blocked
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = when {
                blocked -> Fmt.fa("تلاش زیاد بود؛ ${secondsLeft} ثانیه دیگر امتحان کن")
                error != null -> error!!
                verifying -> "در حال بررسی…"
                else -> " "
            },
            style = MaterialTheme.typography.labelMedium,
            color = if (error != null || blocked) c.error else c.muted,
            textAlign = TextAlign.Center,
            minLines = 1
        )
        Spacer(Modifier.height(14.dp))
        PinPad(
            enabled = !blocked && !verifying,
            keySize = keySize,
            showFingerprint = showBiometric,
            onFingerprint = { launchBiometric() },
            onDigit = { pushDigit(it) },
            onBackspace = {
                if (!verifying && !blocked && entered.isNotEmpty()) {
                    entered = entered.dropLast(1)
                    error = null
                }
            }
        )
    }
}

@Composable
fun PinDots(
    length: Int,
    filled: Int,
    error: Boolean,
    modifier: Modifier = Modifier
) {
    val c = LocalG.current
    val activeColor = if (error) c.error else c.primary
    Row(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(length) { index ->
            val on = index < filled
            val dotSize by animateDpAsState(
                targetValue = if (on) 16.dp else 12.dp,
                label = "pinDotSize"
            )
            Box(
                Modifier.size(18.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier
                        .size(dotSize)
                        .clip(CircleShape)
                        .background(if (on) activeColor else Color.Transparent)
                        .border(1.5.dp, if (on) activeColor else c.stroke, CircleShape)
                )
            }
        }
    }
}

@Composable
fun PinPad(
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    keySize: Dp = 62.dp,
    showFingerprint: Boolean = false,
    onFingerprint: (() -> Unit)? = null
) {
    val rows = listOf("123", "456", "789")
    // Digits read left to right even though the app is RTL.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            rows.forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    row.forEach { ch ->
                        PinKey(label = ch.toString(), enabled = enabled, size = keySize) {
                            onDigit(ch)
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (showFingerprint && onFingerprint != null) {
                    PinIconKey(
                        icon = Icons.Rounded.Fingerprint,
                        description = "ورود با اثر انگشت",
                        enabled = enabled,
                        size = keySize,
                        tint = LocalG.current.primary,
                        onClick = onFingerprint
                    )
                } else {
                    Spacer(Modifier.size(keySize))
                }
                PinKey(label = "0", enabled = enabled, size = keySize) { onDigit('0') }
                PinIconKey(
                    icon = Icons.Rounded.Backspace,
                    description = "پاک کردن",
                    enabled = enabled,
                    size = keySize,
                    tint = LocalG.current.muted,
                    onClick = onBackspace
                )
            }
        }
    }
}

@Composable
private fun PinKey(
    label: String,
    enabled: Boolean,
    size: Dp,
    onClick: () -> Unit
) {
    val c = LocalG.current
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(c.surface)
            .border(1.dp, c.stroke, CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            Fmt.fa(label),
            style = MaterialTheme.typography.headlineSmall.copy(
                fontWeight = FontWeight.SemiBold,
                fontSize = 24.sp
            ),
            color = if (enabled) c.text else c.muted.copy(alpha = 0.45f)
        )
    }
}

@Composable
private fun PinIconKey(
    icon: ImageVector,
    description: String,
    enabled: Boolean,
    size: Dp,
    tint: Color,
    onClick: () -> Unit
) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            description,
            tint = if (enabled) tint else tint.copy(alpha = 0.35f),
            modifier = Modifier.size(27.dp)
        )
    }
}

/** Asks for the current PIN (and optionally a fingerprint) before a sensitive change. */
@Composable
fun PinPromptDialog(
    title: String,
    subtitle: String,
    lock: AppLock,
    onDismiss: () -> Unit,
    onVerified: () -> Unit,
    allowBiometric: Boolean = false
) {
    val c = LocalG.current
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = c.surface,
            border = BorderStroke(1.dp, c.stroke),
            tonalElevation = 0.dp
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = c.text,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(18.dp))
                PinEntryBody(
                    lock = lock,
                    onVerified = onVerified,
                    keySize = 56.dp,
                    allowBiometric = allowBiometric
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onDismiss) { Text("لغو") }
            }
        }
    }
}

/**
 * Two-step PIN creation: type the new PIN, then repeat it. A mismatch starts
 * over with a clear message instead of silently accepting a typo.
 */
@Composable
fun PinSetupDialog(
    title: String,
    subtitle: String,
    lock: AppLock,
    onDismiss: () -> Unit,
    onCreated: () -> Unit
) {
    val c = LocalG.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    var first by remember { mutableStateOf<String?>(null) }
    var entered by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf(false) }
    var shakeKey by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    val shake = remember { Animatable(0f) }
    LaunchedEffect(shakeKey) {
        if (shakeKey > 0) {
            listOf(-22f, 22f, -16f, 16f, -9f, 9f, 0f).forEach { target ->
                shake.animateTo(target, tween(durationMillis = 45))
            }
        }
    }

    fun pushDigit(digit: Char) {
        if (saving || entered.length >= AppLock.PIN_LENGTH) return
        error = false
        message = null
        val next = entered + digit
        entered = next
        if (next.length < AppLock.PIN_LENGTH) return

        val current = first
        if (current == null) {
            first = next
            entered = ""
            return
        }
        if (current != next) {
            first = null
            entered = ""
            error = true
            shakeKey++
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            message = "رمزها یکی نبودند؛ از اول امتحان کن"
            return
        }
        saving = true
        scope.launch {
            val ok = withContext(Dispatchers.Default) { lock.setPin(next) }
            saving = false
            if (ok) {
                entered = ""
                onCreated()
            } else {
                first = null
                entered = ""
                error = true
                message = "رمز باید ۴ رقم باشد"
            }
        }
    }

    val confirming = first != null

    Dialog(onDismissRequest = { if (!saving) onDismiss() }) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = c.surface,
            border = BorderStroke(1.dp, c.stroke),
            tonalElevation = 0.dp
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    if (confirming) "تأیید رمز" else title,
                    style = MaterialTheme.typography.titleLarge,
                    color = c.text,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (confirming) "همان رمز را یک بار دیگر وارد کن" else subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = c.muted,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (confirming) "مرحلهٔ ۲ از ۲" else "مرحلهٔ ۱ از ۲",
                    style = MaterialTheme.typography.labelSmall,
                    color = c.primary
                )
                Spacer(Modifier.height(16.dp))
                Box(Modifier.offset { IntOffset(shake.value.dp.roundToPx(), 0) }) {
                    PinDots(
                        length = AppLock.PIN_LENGTH,
                        filled = entered.length,
                        error = error
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = when {
                        message != null -> message!!
                        saving -> "در حال ذخیره…"
                        else -> " "
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = if (error) c.error else c.muted,
                    textAlign = TextAlign.Center,
                    minLines = 1
                )
                Spacer(Modifier.height(14.dp))
                PinPad(
                    enabled = !saving,
                    keySize = 56.dp,
                    onDigit = { pushDigit(it) },
                    onBackspace = {
                        if (!saving && entered.isNotEmpty()) {
                            entered = entered.dropLast(1)
                            message = null
                            error = false
                        }
                    }
                )
                Spacer(Modifier.height(8.dp))
                TextButton(enabled = !saving, onClick = onDismiss) { Text("لغو") }
            }
        }
    }
}

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
