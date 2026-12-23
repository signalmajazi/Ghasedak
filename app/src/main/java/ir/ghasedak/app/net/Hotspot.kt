package ir.ghasedak.app.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address

data class HotspotState(
    val supported: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O,
    val active: Boolean = false,
    val ssid: String = "",
    val passphrase: String = "",
    /** "wpa2", "wpa3" or "open" - the sender has to build a matching request. */
    val security: String = "wpa2",
    val message: String? = null
)

/**
 * The backup local link, the same way SHAREit works when Wi-Fi Direct cannot
 * be used:
 *
 *  - the receiving phone opens a temporary local-only hotspot (no internet,
 *    no router). Its name and password go into the QR code;
 *  - the sending phone scans the QR, the system asks once "connect to this
 *    network", and the sender joins it automatically and talks to the
 *    receiver over that private local network.
 *
 * Everything stays on the two phones; nothing leaves the local link.
 */
class Hotspot(context: Context) {

    private val appContext = context.applicationContext
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivity =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val main = Handler(Looper.getMainLooper())

    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var joinCallback: ConnectivityManager.NetworkCallback? = null
    private var lastStartAt = 0L
    private var startAttempts = 0
    private var retryStart: Runnable? = null
    private var starting = false

    private val _state = MutableStateFlow(HotspotState())
    val state: StateFlow<HotspotState> = _state.asStateFlow()

    /** Called on the main thread when the joined hotspot disappears. */
    var onJoinLost: (() -> Unit)? = null

    /**
     * Receiver side: opens the temporary hotspot (safe to call repeatedly).
     * While the request is in flight or the hotspot is up this does nothing.
     */
    fun start(force: Boolean = false) {
        if (reservation != null || starting) return
        if (!Net.wifiEnabled(appContext)) {
            _state.value = HotspotState(message = "وای‌فای خاموش است")
            return
        }
        if (!WifiDirect.hasPermission(appContext)) return
        val now = System.currentTimeMillis()
        if (!force && lastStartAt > 0 && now - lastStartAt < 3000) return
        lastStartAt = now
        val m = wifi ?: return
        starting = true
        val cb = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                starting = false
                startAttempts = 0
                reservation = res
                val (ssid, pass, security) = readCredentials(res)
                if (ssid.isBlank()) {
                    runCatching { res.close() }
                    reservation = null
                    Net.localHotspotActive = false
                    _state.value = HotspotState(message = "ساخت شبکهٔ موقت ناموفق بود")
                    return
                }
                Net.localHotspotActive = true
                _state.value = HotspotState(
                    active = true,
                    ssid = ssid,
                    passphrase = pass,
                    security = security
                )
            }

            override fun onStopped() {
                starting = false
                reservation = null
                Net.localHotspotActive = false
                _state.value = HotspotState()
            }

            override fun onFailed(reason: Int) {
                starting = false
                reservation = null
                Net.localHotspotActive = false
                _state.value = HotspotState(message = failureText(reason))
                // ERROR_NO_CHANNEL / ERROR_GENERIC are often transient right
                // after the radio changed; one short retry usually succeeds.
                if ((reason == 1 || reason == 2) && startAttempts < 3) {
                    startAttempts += 1
                    val run = Runnable {
                        retryStart = null
                        if (_state.value.active.not() && Net.wifiEnabled(appContext)) start(force = true)
                    }
                    retryStart?.let { main.removeCallbacks(it) }
                    retryStart = run
                    main.postDelayed(run, 1500L * startAttempts)
                }
            }
        }
        runCatching { m.startLocalOnlyHotspot(cb, main) }
            .onFailure {
                starting = false
                _state.value = HotspotState(message = "ساخت شبکهٔ موقت ممکن نشد")
            }
    }

    /** Receiver side: closes the temporary hotspot. */
    fun stop() {
        retryStart?.let { main.removeCallbacks(it) }
        retryStart = null
        startAttempts = 0
        starting = false
        runCatching { reservation?.close() }
        reservation = null
        Net.localHotspotActive = false
        _state.value = HotspotState()
    }

    @Suppress("DEPRECATION")
    private fun readCredentials(
        res: WifiManager.LocalOnlyHotspotReservation
    ): Triple<String, String, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val cfg = runCatching { res.softApConfiguration }.getOrNull()
            if (cfg != null) {
                val ssid = cfg.ssid.orEmpty().trim().trim('"')
                val pass = cfg.passphrase.orEmpty().trim().trim('"')
                // SoftApConfiguration security types (android.net.wifi.SoftApConfiguration):
                // 0 = open, 1 = WPA2-PSK, 2 = WPA3-SAE (+ transition variants).
                val type = runCatching { cfg.securityType }.getOrDefault(1)
                val security = when (type) {
                    0 -> "open"
                    2 -> "wpa3"
                    else -> "wpa2"
                }
                if (ssid.isNotBlank()) return Triple(ssid, pass, security)
            }
        }
        @Suppress("DEPRECATION")
        val legacy = runCatching { res.wifiConfiguration }.getOrNull()
        val ssid = legacy?.SSID.orEmpty().trim().trim('"')
        val pass = legacy?.preSharedKey.orEmpty().trim().trim('"')
        val security = if (pass.isBlank()) "open" else "wpa2"
        return Triple(ssid, pass, security)
    }

    // Codes from WifiManager.LocalOnlyHotspotCallback (not all are public API).
    private fun failureText(reason: Int): String = when (reason) {
        2 -> "شبکهٔ موقت در دسترس نیست؛ هات‌اسپات یا شبکهٔ دیگری از برنامه روشن است"
        1 -> "کانال وای‌فای برای شبکهٔ موقت آزاد نیست؛ چند لحظه بعد دوباره تلاش کن"
        else -> "شبکهٔ موقت ساخته نشد (وای‌فای و مجوزها را بررسی کن)"
    }

    /**
     * Sender side: asks Android to join the hotspot published in the QR code.
     * The system shows one confirmation ("connect to this network"); after the
     * user accepts, [onResult] receives the network and the receiver's address.
     *
     * The address is read from the link properties, which on many phones
     * arrive a moment after "available"; we wait for them instead of giving
     * up on the first look.
     */
    fun join(
        ssid: String,
        passphrase: String,
        security: String = "wpa2",
        onResult: (Network?, String?) -> Unit
    ) {
        releaseJoin()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            onResult(null, null)
            return
        }
        val cm = connectivity ?: run {
            onResult(null, null)
            return
        }
        if (ssid.isBlank()) {
            onResult(null, null)
            return
        }
        val spec = runCatching {
            WifiNetworkSpecifier.Builder().setSsid(ssid).apply {
                when {
                    security == "open" || passphrase.isBlank() -> Unit
                    security == "wpa3" && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                        setWpa3Passphrase(passphrase)
                    else -> setWpa2Passphrase(passphrase)
                }
            }.build()
        }.getOrNull() ?: run {
            onResult(null, null)
            return
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(spec)
            .build()
        var answered = false

        val cb = object : ConnectivityManager.NetworkCallback() {
            private fun finish(network: Network?, gateway: String?) {
                if (answered) return
                answered = true
                if (gateway == null) {
                    if (joinCallback === this) joinCallback = null
                    runCatching { cm.unregisterNetworkCallback(this) }
                }
                onResult(network, gateway)
            }

            private fun awaitGateway(network: Network, tries: Int) {
                if (answered) return
                val gateway = gatewayOf(cm, network)
                if (gateway != null) {
                    finish(network, gateway)
                    return
                }
                if (tries >= 16) {
                    finish(network, null)
                    return
                }
                // Wait for the DHCP lease / routes to appear (up to ~4s).
                main.postDelayed({
                    try {
                        awaitGateway(network, tries + 1)
                    } catch (_: Exception) {
                        finish(network, null)
                    }
                }, 250)
            }

            override fun onAvailable(network: Network) {
                if (answered) return
                awaitGateway(network, 0)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: android.net.LinkProperties) {
                if (answered) return
                val gateway = gatewayOf(cm, network)
                if (gateway != null) finish(network, gateway)
            }

            override fun onUnavailable() {
                if (answered) return
                answered = true
                if (joinCallback === this) joinCallback = null
                onResult(null, null)
            }

            override fun onLost(network: Network) {
                if (!answered) return
                if (joinCallback === this) joinCallback = null
                onJoinLost?.invoke()
            }
        }
        joinCallback = cb
        runCatching { cm.requestNetwork(request, cb, main) }
            .onFailure {
                if (joinCallback === cb) joinCallback = null
                if (!answered) {
                    answered = true
                    onResult(null, null)
                }
            }
    }

    /** Stops asking to stay on the joined hotspot (the system disconnects it). */
    fun releaseJoin() {
        val cb = joinCallback
        joinCallback = null
        if (cb != null) runCatching { connectivity?.unregisterNetworkCallback(cb) }
    }

    private fun gatewayOf(cm: ConnectivityManager, network: Network): String? {
        val lp = runCatching { cm.getLinkProperties(network) }.getOrNull() ?: return null
        val routes = runCatching { lp.routes }.getOrNull().orEmpty()
        val gateway = routes.firstOrNull { it.isDefaultRoute }?.gateway
            ?: routes.firstOrNull { it.gateway != null }?.gateway
        val host = gateway?.hostAddress
        if (!host.isNullOrBlank() && host != "0.0.0.0") return host
        // Fallback: the phone that opened the hotspot is the ".1" of the subnet.
        val addr = lp.linkAddresses.firstOrNull()?.address
        if (addr is Inet4Address && addr.isSiteLocalAddress) {
            val parts = addr.hostAddress?.split('.') ?: return null
            if (parts.size == 4) return listOf(parts[0], parts[1], parts[2], "1").joinToString(".")
        }
        return null
    }
}
