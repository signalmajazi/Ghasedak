package ir.ghasedak.app.net

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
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
    val selfAddress: String = ""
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

    private val _state = MutableStateFlow(WifiDirectState(supported = manager != null))
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

    /** Called on the main thread when a group is up (and once per formation). */
    var onGroupFormed: ((WifiP2pInfo, String?) -> Unit)? = null
    var onGroupLost: (() -> Unit)? = null

    init {
        channel = runCatching {
            manager?.initialize(appContext, appContext.mainLooper) { }
        }.getOrNull()
        _state.value = _state.value.copy(supported = manager != null && channel != null)
    }

    fun start() {
        if (receiver != null) return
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
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(r, filter)
            }
        }
        if (hasPermission(appContext)) requestInfo()
    }

    private fun handleBroadcast(intent: Intent?) {
        when (intent?.action) {
            WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) ==
                    WifiP2pManager.WIFI_P2P_STATE_ENABLED
                _state.value = _state.value.copy(
                    enabled = enabled,
                    message = if (!enabled) "وای‌فای خاموش است" else _state.value.message
                )
                if (enabled) {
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
                    val address = self.deviceAddress?.takeIf { it.isNotBlank() } ?: _state.value.selfAddress
                    val message = if (_state.value.message == null && self.status == WifiP2pDevice.CONNECTED) {
                        "به گروه وصل شد"
                    } else _state.value.message
                    _state.value = _state.value.copy(selfAddress = address, message = message)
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

    fun setMessage(text: String?) {
        _state.value = _state.value.copy(message = text)
    }

    fun refresh() {
        if (!hasPermission()) return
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
        if (!st.supported || !st.enabled || st.groupFormed) return
        if (!hasPermission(appContext)) return
        createGroup()
    }

    fun requestInfo() {
        val m = manager ?: return
        val c = channel ?: return
        if (!hasPermission(appContext)) return
        runCatching {
            m.requestConnectionInfo(c) { info: WifiP2pInfo? ->
                applyInfo(info)
            }
        }
    }

    private fun applyInfo(info: WifiP2pInfo?) {
        val formed = info?.groupFormed == true
        val previousFormed = _state.value.groupFormed
        if (!formed) {
            if (previousFormed) {
                _state.value = _state.value.copy(
                    groupFormed = false,
                    groupOwner = false,
                    ownerIp = null,
                    selfIp = null,
                    registered = false,
                    message = null
                )
                onGroupLost?.invoke()
            }
            return
        }
        val selfIp = Net.p2pIpv4()
        val ownerIp = info?.groupOwnerAddress?.hostAddress
        val owner = info?.isGroupOwner == true
        _state.value = _state.value.copy(
            groupFormed = true,
            groupOwner = owner,
            ownerIp = ownerIp,
            selfIp = selfIp,
            message = if (owner) "این گوشی میزبان گروه است" else "به میزبان وصل شد"
        )
        if (!previousFormed) {
            onGroupFormed?.invoke(info!!, selfIp)
        }
    }

    fun requestPeers() {
        val m = manager ?: return
        val c = channel ?: return
        if (!hasPermission(appContext)) return
        runCatching {
            m.requestPeers(c) { list ->
                val peers = list?.deviceList?.map { d: WifiP2pDevice ->
                    WifiDirectPeer(
                        name = d.deviceName?.takeIf { it.isNotBlank() } ?: "دستگاه",
                        address = d.deviceAddress ?: "",
                        status = d.status
                    )
                }?.filter { it.address.isNotBlank() }?.sortedBy { if (it.available) 0 else 1 }
                    ?: emptyList()
                _state.value = _state.value.copy(peers = peers)
            }
        }
    }

    fun discover() {
        val m = manager ?: return
        val c = channel ?: return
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
        val c = channel ?: return
        if (!hasPermission(appContext)) {
            _state.value = _state.value.copy(message = "اجازهٔ «دستگاه‌های نزدیک» لازم است")
            return
        }
        runCatching {
            m.createGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(message = "گروه ساخته شد؛ گوشی مقابل را جست‌وجو کن")
                    handler.postDelayed({ requestInfo() }, 1200)
                }

                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(message = failureText(reason))
                }
            })
        }
    }

    fun removeGroup() {
        val m = manager ?: return
        val c = channel ?: return
        runCatching {
            m.removeGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(
                        groupFormed = false,
                        groupOwner = false,
                        ownerIp = null,
                        selfIp = null,
                        registered = false,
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
        val c = channel ?: return
        runCatching {
            m.cancelConnect(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(message = null)
                }

                override fun onFailure(reason: Int) = Unit
            })
        }
    }

    fun connect(address: String) {
        val m = manager ?: return
        val c = channel ?: return
        if (address.isBlank()) return
        if (!hasPermission(appContext)) {
            _state.value = _state.value.copy(message = "اجازهٔ «دستگاه‌های نزدیک» لازم است")
            return
        }
        runCatching {
            val config = WifiP2pConfig().apply {
                deviceAddress = address
                wps.setup = WpsInfo.PBC
            }
            m.connect(c, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(message = "در حال اتصال…")
                }

                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(message = failureText(reason))
                }
            })
        }
    }

    private fun failureText(reason: Int): String = when (reason) {
        WifiP2pManager.P2P_UNSUPPORTED -> "وای‌فای دایرکت پشتیبانی نمی‌شود"
        WifiP2pManager.BUSY -> "مشغول؛ دوباره تلاش کنید"
        WifiP2pManager.ERROR -> "خطای داخلی وای‌فای"
        else -> "ناموفق"
    }

    companion object {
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
