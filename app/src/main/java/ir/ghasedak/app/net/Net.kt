package ir.ghasedak.app.net

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.provider.Settings
import android.os.Build
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Address helpers for the local network.
 *
 * A phone usually has several IPv4 addresses at once (Wi-Fi, Wi-Fi Direct,
 * hotspot, mobile data). Mobile data also looks "site local" (10.x CGNAT), so
 * picking the first site-local address can hand out an address nobody on the
 * Wi-Fi can reach. Everything here prefers the LAN interfaces and leaves the
 * mobile radio out.
 */
object Net {

    private val PREFERRED_PREFIXES = listOf("wlan", "swlan", "ap", "p2p", "eth")
    private val IGNORED_PREFIXES = listOf(
        "rmnet", "ccmni", "radio", "tun", "ppp", "dummy", "sit", "ip6tnl", "v4-", "clat"
    )

    /**
     * The network outgoing connections should use when it is not the system
     * default: the temporary hotspot this phone joined (the backup link) or
     * the Wi-Fi Direct group. Without it Android would try mobile data.
     */
    @Volatile
    var boundNetwork: android.net.Network? = null

    /**
     * True while a Wi-Fi Direct group is up (owner or client). Most phones do
     * not list the group interface (p2p0) in ConnectivityManager, so this flag
     * is what tells the binder not to pin the process to some other Wi-Fi:
     * a pinned process sends packets for 192.168.49.x out of the wrong
     * interface and the other phone can never be reached.
     */
    @Volatile
    var p2pGroupActive: Boolean = false

    /**
     * True while this phone is serving its own temporary local hotspot (the
     * QR screen link). Just like a Wi-Fi Direct group, the process must not
     * stay pinned to a home Wi-Fi or the SIM: clients of the hotspot live on
     * another subnet and could never be reached from the pinned network.
     */
    @Volatile
    var localHotspotActive: Boolean = false

    /** Application context, set once by Core, so sockets can be pinned to the P2P link. */
    @Volatile
    var appContext: Context? = null

    @Volatile
    private var cachedP2p: android.net.Network? = null
    @Volatile
    private var cachedP2pAt = 0L

    /**
     * The Wi-Fi Direct network (192.168.49.0/24), when a group is running.
     * Sockets created while the phone's default network is mobile data are
     * tied to that network, so a plain socket could not reach the group owner
     * even though the p2p interface is up. Pinning to this network fixes it.
     */
    fun p2pNetwork(): android.net.Network? {
        val now = System.currentTimeMillis()
        if (now - cachedP2pAt < 4000) return cachedP2p
        cachedP2pAt = now
        val found = findP2pNetwork()
        cachedP2p = found
        return found
    }

    /** Looks for the Wi-Fi Direct network right now, bypassing the short cache. */
    private fun findP2pNetwork(): Network? {
        val ctx = appContext ?: return null
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching null
            cm.allNetworks?.firstOrNull { n ->
                val lp = cm.getLinkProperties(n) ?: return@firstOrNull false
                lp.linkAddresses.any { la ->
                    val a = la.address
                    a is Inet4Address && a.hostAddress?.let { isP2pAddress(it) } == true
                }
            }
        }.getOrNull()
    }

    /**
     * The local network that traffic to the other phone should leave through:
     * the joined hotspot, the Wi-Fi Direct group, or a Wi-Fi LAN. Mobile data
     * is never used, so SIM internet cannot hijack the transfer.
     */
    fun localNetwork(context: Context): Network? {
        boundNetwork?.let { return it }
        findP2pNetwork()?.let { return it }
        // A Wi-Fi Direct group is running but the system does not expose it
        // as a Network: do not pin traffic to another Wi-Fi or the SIM. With
        // no binding the kernel route for 192.168.49.0/24 (p2p0) is used.
        if (p2pGroupActive) return null
        if (localHotspotActive) return null
        heldWifiNetwork?.let { held ->
            val stillUp = runCatching {
                val cm = context.applicationContext
                    .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                cm?.getNetworkCapabilities(held)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }.getOrDefault(false)
            if (stillUp) return held
        }
        val app = appContext ?: context.applicationContext
        return runCatching {
            val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching null
            cm.allNetworks?.firstOrNull { n ->
                val caps = cm.getNetworkCapabilities(n) ?: return@firstOrNull false
                if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@firstOrNull false
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstOrNull false
                val lp = cm.getLinkProperties(n) ?: return@firstOrNull false
                lp.linkAddresses.any { la ->
                    val a = la.address
                    a is Inet4Address && a.isSiteLocalAddress && !a.isLoopbackAddress
                }
            }
        }.getOrNull()
    }

    @Volatile
    private var boundProcessNetwork: Network? = null
    @Volatile
    private var processBound = false

    /**
     * Makes every socket this process opens (including the UDP discovery
     * socket) prefer the local Wi-Fi / Wi-Fi Direct / hotspot network instead
     * of mobile data. This is what keeps the link alive when SIM internet is
     * on and the Wi-Fi has no internet: Android would otherwise pick the SIM.
     */
    fun bindProcessToLocalNetwork(context: Context) {
        val app = appContext ?: context.applicationContext
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val target = localNetwork(app)
        if (processBound && target == boundProcessNetwork) return
        // target == null clears any old binding (null means "let the system
        // route", which is what a Wi-Fi Direct group needs when it has no
        // Network object of its own).
        val ok = runCatching { cm.bindProcessToNetwork(target) }.isSuccess
        if (ok) {
            boundProcessNetwork = target
            processBound = true
        }
    }

    // ------------------------------------------------------------------ SIM data

    /**
     * True when the SIM's mobile data is on (a cellular data network is up),
     * whether or not it is the default route. A normal app cannot switch
     * mobile data off on its own; this is used to explain the interference
     * and send the user to the one-tap system panel.
     */
    fun mobileDataActive(context: Context): Boolean = runCatching {
        val cm = context.applicationContext
            .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val networks = cm.allNetworks ?: return@runCatching false
        networks.any { n ->
            val caps = cm.getNetworkCapabilities(n) ?: return@any false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }.getOrDefault(false)

    /**
     * Opens the system "Internet" panel, which holds both the mobile-data and
     * the Wi-Fi switches (Android 10+). One tap on the SIM switch and the app
     * continues on its own. Older versions fall back to the wireless settings.
     */
    fun openInternetPanel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val shown = runCatching {
                context.startActivity(
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.isSuccess
            if (shown) return
        }
        val opened = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.isSuccess
        if (!opened) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    // ------------------------------------------------------- keeping Wi-Fi up

    @Volatile
    private var heldWifiNetwork: Network? = null
    private var wifiHoldCallback: ConnectivityManager.NetworkCallback? = null
    private var wifiHoldContext: Context? = null

    /**
     * Android treats a Wi-Fi network without internet as "useless" when mobile
     * data is on and quietly moves apps to the SIM. Asking the system for a
     * Wi-Fi network that does not require the internet capability keeps the
     * radio attached to the local-only Wi-Fi (shared LAN, a phone's hotspot,
     * Wi-Fi Direct) so the two phones stay reachable even with data on.
     */
    fun holdLocalWifi(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val app = context.applicationContext
        if (wifiHoldCallback != null) return
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = runCatching {
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
        }.getOrNull() ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                heldWifiNetwork = network
                bindProcessToLocalNetwork(app)
            }

            override fun onLost(network: Network) {
                if (heldWifiNetwork == network) heldWifiNetwork = null
            }

            override fun onUnavailable() {
                if (wifiHoldCallback === this) {
                    wifiHoldCallback = null
                    wifiHoldContext = null
                }
            }
        }
        val ok = runCatching { cm.requestNetwork(request, cb) }.isSuccess
        if (ok) {
            wifiHoldCallback = cb
            wifiHoldContext = app
        }
    }

    fun releaseLocalWifi() {
        val cb = wifiHoldCallback ?: return
        val ctx = wifiHoldContext
        wifiHoldCallback = null
        wifiHoldContext = null
        heldWifiNetwork = null
        runCatching {
            val cm = ctx?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(cb)
        }
    }

    /**
     * Called periodically by the app: keeps the Wi-Fi hold in sync with the
     * radio state and pins the process to the local network. Skipped while a
     * Wi-Fi Direct group or a joined hotspot is already holding the radio, so
     * the extra request cannot fight with them for the Wi-Fi interface.
     */
    fun syncLocalNetwork(context: Context) {
        val app = appContext ?: context.applicationContext
        if (!wifiEnabled(app)) {
            releaseLocalWifi()
            bindProcessToLocalNetwork(app)
            return
        }
        val p2pUp = p2pGroupActive || localHotspotActive || findP2pNetwork() != null
        val hotspotHeld = boundNetwork != null
        if (!p2pUp && !hotspotHeld) holdLocalWifi(app) else releaseLocalWifi()
        bindProcessToLocalNetwork(app)
    }

    /**
     * A fresh TCP socket for [target]. Pinned to the joined hotspot when one is
     * held, or to the Wi-Fi Direct network when the target lives on the P2P
     * subnet; otherwise a plain socket on the system default network.
     */
    fun newSocket(target: String? = null): java.net.Socket {
        val net = boundNetwork
            ?: target?.takeIf { it.isNotBlank() && isP2pAddress(it) }?.let { p2pNetwork() }
        if (net != null) {
            runCatching { net.socketFactory.createSocket() }.getOrNull()?.let { return it }
        }
        val plain = java.net.Socket()
        // Many phones do not list the Wi-Fi Direct group as a Network in
        // ConnectivityManager. Binding the socket straight to the p2p
        // interface (which needs no Network object) keeps it off the SIM and
        // the home Wi-Fi route, so 192.168.49.1 is reached.
        if (net == null && target != null && target.isNotBlank() && isP2pAddress(target)) {
            p2pLocalAddress()?.let { local ->
                runCatching { plain.bind(java.net.InetSocketAddress(local, 0)) }
            }
        } else if (net == null && target != null && target.isNotBlank() && localHotspotActive) {
            // The phone that opened the temporary hotspot has no Network
            // object for it either. Binding to our address on the hotspot's
            // subnet makes outgoing calls to the joined phone take that
            // interface instead of the SIM or a home Wi-Fi.
            localAddressOnSubnet(target)?.let { local ->
                runCatching { plain.bind(java.net.InetSocketAddress(local, 0)) }
            }
        }
        return plain
    }

    /** Our own IPv4 address on any local interface that shares the /24 subnet of [target]. */
    fun localAddressOnSubnet(target: String): InetAddress? {
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        }.getOrDefault(emptyList())
        for (nif in interfaces) {
            if (!nif.isUp || nif.isLoopback) continue
            val name = nif.name.lowercase()
            if (IGNORED_PREFIXES.any { name.startsWith(it) } || name.contains("vpn")) continue
            val addrs = runCatching { nif.inetAddresses.toList() }.getOrDefault(emptyList())
            for (a in addrs) {
                if (a !is Inet4Address || !a.isSiteLocalAddress || a.isLoopbackAddress) continue
                val host = a.hostAddress ?: continue
                if (isSameSubnet(target, host)) return a
            }
        }
        return null
    }

    /** Our own IPv4 address on the Wi-Fi Direct interface, if a group is up. */
    fun p2pLocalAddress(): InetAddress? {
        val nif = p2pInterface() ?: return null
        return runCatching {
            nif.inetAddresses.toList().firstOrNull {
                it is Inet4Address && it.isSiteLocalAddress && !it.isLoopbackAddress
            }
        }.getOrNull()
    }

    /** The Wi-Fi Direct interface (p2p0 / p2p-wlan0-0) while a group is up. */
    fun p2pInterface(): NetworkInterface? {
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        }.getOrDefault(emptyList())
        for (nif in interfaces) {
            val name = nif.name.lowercase()
            if (!name.startsWith("p2p") || !nif.isUp) continue
            val hasV4 = runCatching {
                nif.inetAddresses.toList().any {
                    it is Inet4Address && it.isSiteLocalAddress && !it.isLoopbackAddress
                }
            }.getOrDefault(false)
            if (hasV4) return nif
        }
        return null
    }

    /** Best single address to hand out (QR, discovery), or null. */
    fun localIpv4(context: Context? = null): String? = localIpv4s(context).firstOrNull()

    /**
     * Every usable IPv4 address, best first: Wi-Fi station, hotspot, Wi-Fi
     * Direct, then other LAN interfaces. Mobile data and VPN are skipped.
     */
    fun localIpv4s(context: Context? = null): List<String> {
        val out = LinkedHashSet<String>()

        // 1) Ask ConnectivityManager for Wi-Fi-family networks first: this
        // knows which interface is really the Wi-Fi radio.
        if (context != null) {
            runCatching {
                val cm = context.applicationContext
                    .getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return@runCatching
                val networks = cm.allNetworks ?: return@runCatching
                networks.forEach { network ->
                    val caps = cm.getNetworkCapabilities(network) ?: return@forEach
                    if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return@forEach
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@forEach
                    val lp = cm.getLinkProperties(network) ?: return@forEach
                    lp.linkAddresses.forEach { la ->
                        val a = la.address
                        if (a is Inet4Address && a.isSiteLocalAddress && !a.isLoopbackAddress) {
                            a.hostAddress?.let { out.add(it) }
                        }
                    }
                }
            }
        }

        // 2) Interface names, ordered so Wi-Fi beats everything else.
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        }.getOrDefault(emptyList())
        val ordered = interfaces.sortedBy { nif ->
            val n = nif.name.lowercase()
            PREFERRED_PREFIXES.indexOfFirst { n.startsWith(it) }.let { if (it < 0) 99 else it }
        }
        ordered.forEach { nif ->
            if (!nif.isUp || nif.isLoopback) return@forEach
            val name = nif.name.lowercase()
            if (IGNORED_PREFIXES.any { name.startsWith(it) } || name.contains("vpn")) return@forEach
            runCatching {
                nif.inetAddresses.toList().forEach { addr ->
                    if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { out.add(it) }
                    }
                }
            }
        }
        return out.toList()
    }

    /** IPv4 of the Wi-Fi Direct interface (p2p0 / p2p-wlan0), if a group is up. */
    fun p2pIpv4(): String? {
        val interfaces = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        }.getOrDefault(emptyList())
        for (nif in interfaces) {
            val name = nif.name.lowercase()
            if (!nif.isUp || !name.startsWith("p2p")) continue
            val addresses = runCatching { nif.inetAddresses.toList() }.getOrDefault(emptyList())
            for (addr in addresses) {
                if (addr is Inet4Address && addr.isSiteLocalAddress && !addr.isLoopbackAddress) {
                    return addr.hostAddress
                }
            }
        }
        return null
    }

    /** Broadcast address for every IPv4 interface, plus the global broadcast. */
    fun broadcastTargets(): List<InetAddress> {
        val out = mutableListOf<InetAddress>()
        runCatching { out.add(InetAddress.getByName("255.255.255.255")) }
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return out
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (ia in nif.interfaceAddresses) {
                    val b = ia.broadcast ?: continue
                    if (b is Inet4Address && out.none { it.hostAddress == b.hostAddress }) out.add(b)
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    fun isSameSubnet(a: String, b: String): Boolean {
        val pa = a.split('.')
        val pb = b.split('.')
        if (pa.size != 4 || pb.size != 4) return false
        return pa[0] == pb[0] && pa[1] == pb[1] && pa[2] == pb[2]
    }

    /** Android's Wi-Fi Direct group always lives on 192.168.49.0/24. */
    fun isP2pAddress(ip: String): Boolean = isSameSubnet(ip, "192.168.49.1")

    /** True when the Wi-Fi radio is on. Wi-Fi Direct cannot work without it. */
    fun wifiEnabled(context: Context): Boolean = runCatching {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wm?.isWifiEnabled == true
    }.getOrDefault(false)

    /**
     * Every IPv4 host on the same /24 subnet as this phone, best local
     * network first. Used for an active unicast sweep when broadcast
     * discovery is blocked.
     */
    fun sweepTargets(context: Context? = null): List<InetAddress> {
        val ctx = context ?: appContext
        val out = LinkedHashSet<String>()
        val mine = localIpv4s(ctx)
        for (self in mine.take(3)) {
            val parts = self.split('.')
            if (parts.size != 4) continue
            val prefix = parts[0] + "." + parts[1] + "." + parts[2] + "."
            for (i in 1..254) {
                val host = prefix + i
                if (host != self) out.add(host)
            }
        }
        return out.mapNotNull { ip ->
            runCatching { InetAddress.getByName(ip) }.getOrNull()
        }
    }

    /**
     * Android 10–12 additionally needs Location services switched on for
     * Wi-Fi Direct (Android 13+ does not, because the app asks for the nearby
     * devices permission without location). Returns true where it is not needed.
     */
    fun locationEnabled(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lm = context.applicationContext
                .getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
            lm?.isLocationEnabled == true
        } else {
            Settings.Secure.getInt(
                context.contentResolver, Settings.Secure.LOCATION_MODE, 0
            ) != 0
        }
    }.getOrDefault(true)

    fun openLocationSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /**
     * Opens the system Wi-Fi switch. Since Android 10 an app can no longer
     * turn Wi-Fi on by itself, so the quick panel is the closest thing to
     * "the app turned it on": one tap and the user is back in the app, which
     * then continues connecting on its own.
     */
    fun openWifiPanel(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                context.startActivity(
                    Intent(Settings.Panel.ACTION_WIFI).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.onFailure {
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            }
            return
        }
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        @Suppress("DEPRECATION")
        val on = runCatching { wm?.setWifiEnabled(true) == true }.getOrDefault(false)
        if (!on) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}
