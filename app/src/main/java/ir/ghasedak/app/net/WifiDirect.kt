package ir.ghasedak.app.net

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.WpsInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiDirectPeer(
    val name: String,
    val address: String,
    val status: Int
) {
    val available: Boolean get() = status == WifiP2pDevice.AVAILABLE
}

data class WifiDirectState(
    val supported: Boolean = false,
    val enabled: Boolean = true,
    val groupFormed: Boolean = false,
    val groupOwner: Boolean = false,
    val ownerIp: String? = null,
    val selfIp: String? = null,
    val peers: List<WifiDirectPeer> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    /** True once this phone has reached the other one inside the group. */
    val registered: Boolean = false,
    /** This phone's own Wi-Fi Direct device address (goes into the QR code). */
    val selfAddress: String = "",
    /** This phone's Wi-Fi Direct device name (fallback when addresses differ). */
    val selfName: String = "",
    /**
     * Name and passphrase of the Wi-Fi network this phone hosts as group
     * owner. Android 10+ hides the group owner's P2P MAC, so this is how the
     * scanner joins: exactly like joining a normal Wi-Fi network.
     */
    val groupSsid: String = "",
    val groupPass: String = ""
)

/**
 * Wi-Fi Direct transport: two phones talk directly with no router and no
 * internet.
 *
 * Both phones open the app, one finds the other and connects; Android forms a
 * group and one side becomes the group owner (192.168.49.1). After that the
 * normal discovery and transfer layers take over: the non-owner calls the
 * owner once (Core does this from [onGroupFormed]) and both sides learn each
 * other's address and port, so sending works in both directions.
 */
class WifiDirect(context: Context) {

    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null
    private val handler = Handler(Looper.getMainLooper())

    /** createGroup attempts left; reset whenever Wi-Fi or the group changes. */
    private var groupAttempts = 0
    private var groupAttemptAt = 0L
    private var groupRetry: Runnable? = null

    /**
     * True from the moment this phone drops its own group to join the other
     * phone until the new group comes up. The removal broadcast must not be
     * reported as a lost connection: the join waiting for it would abort
     * before Wi-Fi Direct even starts the new group (the old bug that made
     * every scan fail when both phones had prepared their own group).
     */
    private var leavingGroupForJoin = false

    /** Gives up a connect request that was accepted but never formed a group. */
    private var connectWatchdog: Runnable? = null

    /** Asks the system for the group state while a connect is pending. */
    private var connectPoll: Runnable? = null

    private val _state = MutableStateFlow(WifiDirectState(supported = manager != null))
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    /** Called on the main thread when a group is up (and once per formation). */
    var onGroupFormed: ((WifiP2pInfo, String?) -> Unit)? = null
    var onGroupLost: (() -> Unit)? = null

    init {
        ensureChannel()
    }

    /**
     * The channel can be missing when the app was created before the
     * permission was granted (or the P2P service restarted), so every call
     * re-opens it instead of giving up for the rest of the process lifetime.
     */
    private fun ensureChannel(): WifiP2pManager.Channel? {
        channel?.let { return it }
        val m = manager ?: return null
        val ch = runCatching {
            m.initialize(appContext, appContext.mainLooper) { }
        }.getOrNull() ?: return null
        channel = ch
        if (!_state.value.supported) _state.value = _state.value.copy(supported = true)
        return ch
    }

    fun start() {
        if (receiver != null) return
        val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val wifiOn = runCatching { wm?.isWifiEnabled == true }.getOrDefault(false)
        _state.value = _state.value.copy(enabled = wifiOn)
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                runCatching { handleBroadcast(intent) }
            }
        }
        receiver = r
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(r, filter)
            }
        }
        if (hasPermission(appContext)) {
            requestDeviceInfo()
            requestInfo()
        }
    }

    private fun handleBroadcast(intent: Intent?) {
        when (intent?.action) {
            WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                val state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1)
                val on = state == WifiManager.WIFI_STATE_ENABLED
                _state.value = _state.value.copy(
                    enabled = on,
                    message = if (!on) "وای‌فای خاموش است" else _state.value.message
                )
                if (on) {
                    groupAttempts = 0
                    requestInfo()
                    requestPeers()
                }
            }
            WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) ==
                    WifiP2pManager.WIFI_P2P_STATE_ENABLED
                _state.value = _state.value.copy(
                    enabled = enabled,
                    message = if (!enabled) "وای‌فای خاموش است" else _state.value.message
                )
                if (enabled) {
                    groupAttempts = 0
                    requestInfo()
                    requestPeers()
                }
            }
            WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                requestInfo()
                requestPeers()
            }
            WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                requestPeers()
            }
            WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                val self = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
                }
                if (self != null) {
                    // On Android 10+ the system hides this phone's real P2P
                    // MAC from apps and reports 02:00:00:00:00:00 instead.
                    // Keeping that placeholder would end up in the QR code
                    // and every scan would try to connect to it and fail.
                    val address = self.deviceAddress?.takeIf { isUsableAddress(it) } ?: _state.value.selfAddress
                    val name = self.deviceName?.takeIf { it.isNotBlank() } ?: _state.value.selfName
                    val message = if (_state.value.message == null && self.status == WifiP2pDevice.CONNECTED) {
                        "به گروه وصل شد"
                    } else _state.value.message
                    _state.value = _state.value.copy(selfAddress = address, selfName = name, message = message)
                }
            }
        }
    }

    fun stop() {
        runCatching { appContext.unregisterReceiver(receiver) }
        receiver = null
        handler.removeCallbacksAndMessages(null)
    }

    fun hasPermission(): Boolean = hasPermission(appContext)

    /** Marks that the two phones have found each other in the group. */
    fun markRegistered() {
        _state.value = _state.value.copy(
            registered = true,
            message = "جفت شد؛ حالا می‌توانید فایل بفرستید"
        )
    }

    /** Re-reads the group state (the P2P service sometimes drops a broadcast). */
    fun refreshGroup() {
        if (!hasPermission(appContext)) return
        requestInfo()
    }

    fun setMessage(text: String?) {
        _state.value = _state.value.copy(message = text)
    }

    fun refresh() {
        if (!hasPermission()) return
        requestDeviceInfo()
        requestInfo()
        requestPeers()
    }

    /**
     * Makes this phone ready to be joined directly: a Wi-Fi Direct group is
     * created so the phone becomes its owner (192.168.49.1). The QR code then
     * carries this phone's P2P address and the scanner joins without any
     * router or internet. Does nothing when a group already exists or when the
     * phone cannot do Wi-Fi Direct.
     */
    fun ensureGroup() {
        val st = _state.value
        if (!st.supported) return
        if (!Net.wifiEnabled(appContext)) {
            _state.value = st.copy(enabled = false, message = "وای‌فای خاموش است")
            return
        }
        if (!hasPermission(appContext)) return
        val now = System.currentTimeMillis()
        if (st.groupFormed) {
            // Already the host: nothing to do.
            if (st.groupOwner) return
            // We are only a client in someone else's group; leave it so this
            // phone becomes the owner the scanner joins.
            if (now - groupAttemptAt < 5000) return
            groupAttemptAt = now
            removeGroupThen(900) { if (!_state.value.groupFormed && Net.wifiEnabled(appContext)) createGroup() }
            return
        }
        // A createGroup that is already running must not be stacked up.
        if (now - groupAttemptAt < 3000 && groupAttemptAt > 0) return
        groupAttemptAt = now
        groupAttempts = 0
        createGroup()
    }

    /** Tries a few times because the P2P service is often BUSY right after launch. */
    private fun scheduleGroupRetry() {
        groupRetry?.let { handler.removeCallbacks(it) }
        if (groupAttempts >= 3) return
        val run = Runnable {
            if (!_state.value.groupFormed && Net.wifiEnabled(appContext)) createGroup()
        }
        groupRetry = run
        handler.postDelayed(run, 1500)
    }

    fun requestInfo() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        if (!hasPermission(appContext)) return
        requestDeviceInfo()
        requestGroup()
        runCatching {
            m.requestConnectionInfo(c) { info: WifiP2pInfo? ->
                applyInfo(info)
            }
        }
    }

    /**
     * Reads the group owner's Wi-Fi name and passphrase. The scanner puts
     * these in the QR code and joins the group like a normal Wi-Fi network,
     * which works on Android 10+ where the owner's P2P MAC is hidden.
     */
    fun requestGroup() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        if (!hasPermission(appContext)) return
        runCatching {
            m.requestGroupInfo(c) { group: WifiP2pGroup? ->
                if (group == null) {
                    if (!_state.value.groupFormed) {
                        _state.value = _state.value.copy(groupSsid = "", groupPass = "")
                    }
                } else {
                    val st = _state.value
                    val owner = group.isGroupOwner || st.groupOwner
                    val ssid = group.networkName?.trim()?.trim('"').orEmpty()
                    val pass = group.passphrase?.trim()?.trim('"').orEmpty()
                    _state.value = st.copy(
                        groupOwner = owner,
                        groupSsid = if (owner) ssid else st.groupSsid,
                        groupPass = if (owner) pass else st.groupPass
                    )
                }
            }
        }
    }

    /**
     * The "this device changed" broadcast is easy to miss when the permission
     * is granted after Wi-Fi was already on, which would leave the QR code
     * without a direct address. Asking for the device info explicitly fills
     * it in every time.
     */
    private fun requestDeviceInfo() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        if (!hasPermission(appContext)) return
        runCatching {
            m.requestDeviceInfo(c) { device: WifiP2pDevice? ->
                val address = device?.deviceAddress?.takeIf { isUsableAddress(it) }
                val name = device?.deviceName?.takeIf { it.isNotBlank() }
                if (address != null || name != null) {
                    _state.value = _state.value.copy(
                        selfAddress = address ?: _state.value.selfAddress,
                        selfName = name ?: _state.value.selfName
                    )
                }
            }
        }
    }

    private fun applyInfo(info: WifiP2pInfo?) {
        val formed = info?.groupFormed == true
        Net.p2pGroupActive = formed
        val previousFormed = _state.value.groupFormed
        if (!formed) {
            if (previousFormed) {
                _state.value = _state.value.copy(
                    groupFormed = false,
                    groupOwner = false,
                    ownerIp = null,
                    selfIp = null,
                    registered = false,
                    groupSsid = "",
                    groupPass = "",
                    message = null
                )
                if (leavingGroupForJoin) {
                    // We removed our own group on purpose to join the other
                    // phone: this removal is not a lost connection.
                    leavingGroupForJoin = false
                } else {
                    onGroupLost?.invoke()
                }
            }
            return
        }
        val selfIp = Net.p2pIpv4()
        val ownerIp = info?.groupOwnerAddress?.hostAddress
        val owner = info?.isGroupOwner == true
        groupAttempts = 0
        leavingGroupForJoin = false
        groupRetry?.let { handler.removeCallbacks(it) }
        clearConnectWatchdog()
        _state.value = _state.value.copy(
            groupFormed = true,
            groupOwner = owner,
            ownerIp = ownerIp,
            selfIp = selfIp,
            message = if (owner) "این گوشی میزبان گروه است" else "به میزبان وصل شد"
        )
        if (!previousFormed) {
            requestDeviceInfo()
            requestGroup()
            handler.postDelayed({ requestGroup() }, 800)
            onGroupFormed?.invoke(info!!, selfIp)
        } else if (owner) {
            // The owner's name/passphrase may arrive a moment after the group.
            requestGroup()
        }
    }

    fun requestPeers() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        if (!hasPermission(appContext)) return
        runCatching {
            m.requestPeers(c) { list ->
                val peers = list?.deviceList?.map { d: WifiP2pDevice ->
                    WifiDirectPeer(
                        name = d.deviceName?.takeIf { it.isNotBlank() } ?: "دستگاه",
                        address = d.deviceAddress ?: "",
                        status = d.status
                    )
                }?.filter { isUsableAddress(it.address) }?.sortedBy { if (it.available) 0 else 1 }
                    ?: emptyList()
                _state.value = _state.value.copy(peers = peers)
            }
        }
    }

    fun discover() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        if (!hasPermission(appContext)) {
            _state.value = _state.value.copy(message = "اجازهٔ «دستگاه‌های نزدیک» لازم است")
            return
        }
        runCatching {
            m.discoverPeers(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (_state.value.message == null) {
                        _state.value = _state.value.copy(message = "در حال جست‌وجوی گوشی‌های اطراف…")
                    }
                }

                override fun onFailure(reason: Int) {
                    // BUSY simply means a discovery is already running.
                    if (reason != WifiP2pManager.BUSY) {
                        _state.value = _state.value.copy(message = failureText(reason))
                    }
                }
            })
        }
    }

    fun createGroup() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        if (!Net.wifiEnabled(appContext)) {
            _state.value = _state.value.copy(enabled = false, message = "وای‌فای خاموش است")
            return
        }
        if (!hasPermission(appContext)) {
            _state.value = _state.value.copy(message = "اجازهٔ «دستگاه‌های نزدیک» لازم است")
            return
        }
        groupAttempts += 1
        runCatching {
            m.createGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    groupAttempts = 0
                    _state.value = _state.value.copy(message = "گروه ساخته شد؛ گوشی مقابل را جست‌وجو کن")
                    requestDeviceInfo()
                    requestInfo()
                    handler.postDelayed({ requestInfo(); requestGroup(); requestDeviceInfo() }, 800)
                }

                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(message = failureText(reason))
                    if (reason == WifiP2pManager.BUSY || reason == WifiP2pManager.ERROR) {
                        scheduleGroupRetry()
                    }
                }
            })
        }
    }

    /**
     * Sender side: joins the group the other phone owns (it showed the QR).
     *
     * The address from the QR code is tried first. When the system rejects it
     * (busy radio, or the other phone reports a different P2P address because
     * the vendor randomises it), Wi-Fi Direct discovery is used to look the
     * phone up by name and the address reported by the system is used.
     */
    fun joinGroup(address: String, name: String = "", onResult: (Boolean) -> Unit = {}) {
        if (!validateForConnect(onResult)) return
        // The address in the QR code may be empty or the masked placeholder
        // Android 10+ reports for the phone's own P2P MAC. In that case the
        // real address is learned from discovery instead.
        val target = if (isUsableAddress(address)) address else ""
        val st = _state.value
        if (st.groupFormed) {
            // A leftover group from an earlier attempt (or our own old group
            // when this phone just showed its code) blocks a new connect.
            // It is removed on purpose: do not report that as a lost link.
            leavingGroupForJoin = true
            removeGroupThen(1000) { startConnectFlow(target, name, onResult) }
        } else {
            startConnectFlow(target, name, onResult)
        }
    }

    private fun startConnectFlow(address: String, name: String, onResult: (Boolean) -> Unit) {
        if (!isUsableAddress(address)) {
            // The other phone's P2P address was not known yet (or the vendor
            // randomises it): find it by Wi-Fi Direct discovery instead.
            discoverFor(address, name, onResult)
        } else {
            connectAttempt(address, name, 1, false, onResult)
        }
    }

    private fun validateForConnect(onResult: (Boolean) -> Unit): Boolean {
        if (manager == null) { onResult(false); return false }
        if (ensureChannel() == null) { onResult(false); return false }
        if (!Net.wifiEnabled(appContext)) {
            _state.value = _state.value.copy(enabled = false, message = "وای‌فای خاموش است")
            onResult(false)
            return false
        }
        if (!hasPermission(appContext)) {
            _state.value = _state.value.copy(message = "اجازهٔ «دستگاه‌های نزدیک» لازم است")
            onResult(false)
            return false
        }
        if (!_state.value.supported) {
            _state.value = _state.value.copy(message = failureText(WifiP2pManager.P2P_UNSUPPORTED))
            onResult(false)
            return false
        }
        return true
    }

    private fun removeGroupThen(delayMs: Long, then: () -> Unit) {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        val run = Runnable {
            // The old group is gone by now: forget it locally so the next
            // group always counts as a new formation even when the removal
            // broadcast is late or was dropped by the vendor.
            if (_state.value.groupFormed) {
                _state.value = _state.value.copy(
                    groupFormed = false,
                    groupOwner = false,
                    ownerIp = null,
                    selfIp = null,
                    registered = false,
                    groupSsid = "",
                    groupPass = "",
                    message = null
                )
            }
            Net.p2pGroupActive = false
            then()
        }
        runCatching {
            m.removeGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { handler.postDelayed(run, delayMs) }
                override fun onFailure(reason: Int) { handler.postDelayed(run, delayMs) }
            })
        }.onFailure { handler.postDelayed(run, delayMs) }
    }

    /** Drops the current connect request if no group is up within [delayMs]. */
    private fun scheduleConnectWatchdog(delayMs: Long, onTimeout: () -> Unit) {
        val m = manager
        val c = ensureChannel()
        clearConnectWatchdog()
        // A vendor may drop the "connection changed" broadcast; asking the
        // system every so often is what makes the join notice the group.
        val poll = object : Runnable {
            override fun run() {
                if (connectPoll !== this) return
                if (_state.value.groupFormed) {
                    connectPoll = null
                    return
                }
                pollGroupFormed()
                if (connectPoll === this) handler.postDelayed(this, 1500)
            }
        }
        connectPoll = poll
        handler.postDelayed(poll, 1500)
        val run = Runnable {
            connectWatchdog = null
            clearConnectPoll()
            if (_state.value.groupFormed) return@Runnable
            // The request was accepted by the framework but the other phone
            // never completed it (busy radio, peer out of range, stale
            // address). Clear it so the next try is not rejected as BUSY.
            if (m != null && c != null) {
                runCatching { m.cancelConnect(c, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = Unit
                    override fun onFailure(reason: Int) = Unit
                }) }
            }
            handler.postDelayed({ onTimeout() }, 700)
        }
        connectWatchdog = run
        handler.postDelayed(run, delayMs)
    }

    private fun clearConnectPoll() {
        connectPoll?.let { handler.removeCallbacks(it) }
        connectPoll = null
    }

    /**
     * Asks the system whether the group has formed, and only reports a
     * positive answer. A late "not formed" reply from an earlier query must
     * not tear down a group that has just come up.
     */
    private fun pollGroupFormed() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        if (!hasPermission(appContext)) return
        runCatching {
            m.requestConnectionInfo(c) { info: WifiP2pInfo? ->
                if (info?.groupFormed == true) applyInfo(info)
            }
        }
    }

    private fun clearConnectWatchdog() {
        connectWatchdog?.let { handler.removeCallbacks(it) }
        connectWatchdog = null
        clearConnectPoll()
    }

    private fun connectAttempt(
        address: String,
        name: String,
        attempt: Int,
        triedDiscovery: Boolean,
        onResult: (Boolean) -> Unit
    ) {
        val m = manager ?: run { onResult(false); return }
        val c = ensureChannel() ?: run { onResult(false); return }
        if (!hasPermission(appContext)) { onResult(false); return }
        clearConnectWatchdog()
        if (!isUsableAddress(address)) { discoverFor(address, name, onResult); return }
        runCatching {
            val config = WifiP2pConfig().apply {
                deviceAddress = address
                wps.setup = WpsInfo.PBC
                // The phone that showed the QR code owns the group (192.168.49.1);
                // this phone joins as a client.
                groupOwnerIntent = 0
            }
            m.connect(c, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(message = "در حال اتصال…")
                    scheduleConnectWatchdog(10_000) {
                        if (attempt < 3) {
                            connectAttempt(address, name, attempt + 1, triedDiscovery, onResult)
                        } else if (!triedDiscovery) {
                            discoverFor(address, name, onResult)
                        } else {
                            _state.value = _state.value.copy(message = "گوشی مقابل جواب نداد")
                            onResult(false)
                        }
                    }
                }

                override fun onFailure(reason: Int) {
                    if (reason == WifiP2pManager.P2P_UNSUPPORTED) {
                        _state.value = _state.value.copy(message = failureText(reason))
                        onResult(false)
                        return
                    }
                    if (attempt < 3) {
                        handler.postDelayed(
                            { connectAttempt(address, name, attempt + 1, triedDiscovery, onResult) },
                            1500
                        )
                    } else if (!triedDiscovery) {
                        discoverFor(address, name, onResult)
                    } else {
                        _state.value = _state.value.copy(message = failureText(reason))
                        onResult(false)
                    }
                }
            })
        }.onFailure {
            _state.value = _state.value.copy(message = "خطای داخلی وای‌فای")
            onResult(false)
        }
    }

    /**
     * Looks the other phone up with Wi-Fi Direct discovery (three rounds,
     * about ten seconds) and connects to the address the system reports.
     * This is what makes the QR scan work when the code's address is stale,
     * vendor-randomised or was still empty when the code was made.
     */
    private fun discoverFor(address: String, name: String, onResult: (Boolean) -> Unit) {
        if (manager == null || ensureChannel() == null) { onResult(false); return }
        if (!Net.wifiEnabled(appContext) || !hasPermission(appContext)) { onResult(false); return }
        clearConnectWatchdog()
        _state.value = _state.value.copy(message = "در حال جست‌وجوی گوشی مقابل…")
        discoverOnce()
        var round = 0
        fun next() {
            round += 1
            requestPeers()
            handler.postDelayed({
                if (!Net.wifiEnabled(appContext) || !hasPermission(appContext)) {
                    onResult(false)
                    return@postDelayed
                }
                requestPeers()
                val peer = matchPeer(address, name)
                if (peer != null) {
                    _state.value = _state.value.copy(message = "گوشی مقابل پیدا شد؛ در حال اتصال…")
                    connectAttempt(peer.address, name, 1, true, onResult)
                } else if (round < 4) {
                    discoverOnce()
                    next()
                } else {
                    _state.value = _state.value.copy(message = "گوشی مقابل با وای‌فای دایرکت پیدا نشد")
                    onResult(false)
                }
            }, 3200)
        }
        next()
    }

    private fun discoverOnce() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        runCatching {
            m.discoverPeers(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = Unit
                override fun onFailure(reason: Int) = Unit
            })
        }
    }

    private fun matchPeer(address: String, name: String): WifiDirectPeer? {
        val list = _state.value.peers
        if (isUsableAddress(address)) {
            list.firstOrNull { it.address.equals(address, ignoreCase = true) }?.let { return it }
        }
        if (name.isNotBlank()) {
            list.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { return it }
            list.firstOrNull {
                it.name.isNotBlank() &&
                    (it.name.contains(name, ignoreCase = true) || name.contains(it.name, ignoreCase = true))
            }?.let { return it }
        }
        // Only one device around: that has to be the phone that showed the
        // code, even if the vendor hides or randomises its name/address.
        return list.filter { it.available }.singleOrNull() ?: list.singleOrNull()
    }

    fun removeGroup() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        clearConnectWatchdog()
        runCatching {
            m.removeGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    leavingGroupForJoin = false
                    Net.p2pGroupActive = false
                    _state.value = _state.value.copy(
                        groupFormed = false,
                        groupOwner = false,
                        ownerIp = null,
                        selfIp = null,
                        registered = false,
                        groupSsid = "",
                        groupPass = "",
                        message = "اتصال قطع شد"
                    )
                    onGroupLost?.invoke()
                }

                override fun onFailure(reason: Int) = Unit
            })
        }
    }

    fun cancelConnect() {
        val m = manager ?: return
        val c = ensureChannel() ?: return
        clearConnectWatchdog()
        runCatching {
            m.cancelConnect(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(message = null)
                }

                override fun onFailure(reason: Int) = Unit
            })
        }
    }

    /**
     * Joins a Wi-Fi Direct group by the owner's P2P address (from a scanned
     * QR). A failed start is retried twice because the P2P service may still
     * be finishing its previous state, and the result is reported through
     * [onResult] so the caller never waits blindly for 30 seconds.
     */
    fun connect(address: String, onResult: (Boolean) -> Unit = {}) {
        connectInternal(address, 1, onResult)
    }

    private fun connectInternal(address: String, attempt: Int, onResult: (Boolean) -> Unit) {
        val m = manager ?: run { onResult(false); return }
        val c = ensureChannel() ?: run { onResult(false); return }
        if (address.isBlank()) { onResult(false); return }
        if (!Net.wifiEnabled(appContext)) {
            _state.value = _state.value.copy(enabled = false, message = "وای‌فای خاموش است")
            onResult(false)
            return
        }
        if (!hasPermission(appContext)) {
            _state.value = _state.value.copy(message = "اجازهٔ «دستگاه‌های نزدیک» لازم است")
            onResult(false)
            return
        }
        runCatching {
            val config = WifiP2pConfig().apply {
                deviceAddress = address
                wps.setup = WpsInfo.PBC
                // The phone that showed the QR code owns the group (192.168.49.1);
                // this phone joins as a client.
                groupOwnerIntent = 0
            }
            m.connect(c, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(message = "در حال اتصال…")
                }

                override fun onFailure(reason: Int) {
                    if (attempt < 3 && reason != WifiP2pManager.P2P_UNSUPPORTED) {
                        handler.postDelayed({ connectInternal(address, attempt + 1, onResult) }, 1200)
                    } else {
                        _state.value = _state.value.copy(message = failureText(reason))
                        onResult(false)
                    }
                }
            })
        }.onFailure {
            _state.value = _state.value.copy(message = "خطای داخلی وای‌فای")
            onResult(false)
        }
    }

    private fun failureText(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "وای‌فای دایرکت پشتیبانی نمی‌شود"
        WifiP2pManager.BUSY -> "مشغول؛ دوباره تلاش کنید"
        WifiP2pManager.ERROR -> "خطای داخلی وای‌فای"
        else -> "ناموفق"
    }

    companion object {
        /**
         * Android 10+ replaces this phone's real P2P MAC address with this
         * placeholder for third-party apps (AOSP WifiP2pServiceImpl
         * ANONYMIZED_DEVICE_ADDRESS). It can never be used to connect.
         */
        private const val MASKED_ADDRESS = "02:00:00:00:00:00"

        /** True when [address] is a real peer address usable in a connect(). */
        fun isUsableAddress(address: String?): Boolean {
            val a = address?.trim().orEmpty()
            if (a.isEmpty() || a == MASKED_ADDRESS) return false
            return Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$").matches(a)
        }

        /** Android 13+ replaced location with the nearby-devices permission. */
        fun requiredPermission(): String =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.NEARBY_WIFI_DEVICES
            } else {
                Manifest.permission.ACCESS_FINE_LOCATION
            }

        fun hasPermission(context: Context): Boolean =
            ContextCompat.checkSelfPermission(context, requiredPermission()) ==
                PackageManager.PERMISSION_GRANTED
    }
}
