package ir.ghasedak.app.net

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
