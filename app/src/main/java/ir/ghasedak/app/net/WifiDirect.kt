package ir.ghasedak.app.net

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class WifiDirectState(
    val supported: Boolean = false,
    val groupOwner: Boolean = false,
    val ownerIp: String? = null,
    val peers: List<Pair<String, String>> = emptyList(),
    val message: String? = null
)

/**
 * Wi-Fi Direct fallback: when there is no router at all, one phone becomes the
 * group owner and the other connects straight to it. Everything above this
 * layer (discovery + transfer) works the same once the link exists.
 */
class WifiDirect(context: Context) {

    private val appContext = context.applicationContext
    private val manager: WifiP2pManager? =
        appContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    private var channel: WifiP2pManager.Channel? = null
    private var receiver: BroadcastReceiver? = null

    private val _state = MutableStateFlow(WifiDirectState(supported = manager != null))
    val state: StateFlow<WifiDirectState> = _state.asStateFlow()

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
                when (intent?.action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val enabled = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1) ==
                            WifiP2pManager.WIFI_P2P_STATE_ENABLED
                        if (!enabled) {
                            _state.value = _state.value.copy(message = "وای‌فای خاموش است")
                        }
                    }
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        requestInfo()
                    }
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION -> {
                        requestPeers()
                    }
                }
            }
        }
        receiver = r
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(r, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            appContext.registerReceiver(r, filter)
        }
    }

    fun stop() {
        runCatching { appContext.unregisterReceiver(receiver) }
        receiver = null
    }

    fun requestInfo() {
        val m = manager ?: return
        val c = channel ?: return
        runCatching {
            m.requestConnectionInfo(c) { info: WifiP2pInfo? ->
                if (info != null && info.groupFormed) {
                    _state.value = _state.value.copy(
                        groupOwner = info.isGroupOwner,
                        ownerIp = info.groupOwnerAddress?.hostAddress,
                        message = if (info.isGroupOwner) "این گوشی میزبان گروه است" else "به گروه وصل شد"
                    )
                }
            }
        }
    }

    fun requestPeers() {
        val m = manager ?: return
        val c = channel ?: return
        runCatching {
            m.requestPeers(c) { list ->
                val peers = list?.deviceList?.map { d: WifiP2pDevice ->
                    (d.deviceName ?: "دستگاه") to (d.deviceAddress ?: "")
                } ?: emptyList()
                _state.value = _state.value.copy(peers = peers)
            }
        }
    }

    fun createGroup() {
        val m = manager ?: return
        val c = channel ?: return
        runCatching {
            m.createGroup(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    _state.value = _state.value.copy(message = "گروه ساخته شد")
                    requestInfo()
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
                    _state.value = _state.value.copy(groupOwner = false, ownerIp = null)
                }

                override fun onFailure(reason: Int) = Unit
            })
        }
    }

    fun discover() {
        val m = manager ?: return
        val c = channel ?: return
        runCatching {
            m.discoverPeers(c, object : WifiP2pManager.ActionListener {
                override fun onSuccess() = Unit
                override fun onFailure(reason: Int) {
                    _state.value = _state.value.copy(message = failureText(reason))
                }
            })
        }
    }

    fun connect(address: String) {
        val m = manager ?: return
        val c = channel ?: return
        runCatching {
            val config = android.net.wifi.p2p.WifiP2pConfig().apply {
                deviceAddress = address
                wps.setup = android.net.wifi.WpsInfo.PBC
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
}
