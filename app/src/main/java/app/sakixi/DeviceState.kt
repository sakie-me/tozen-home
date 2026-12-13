package app.sakixi

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager
import java.net.Inet4Address
import java.net.Inet6Address

/** Int states: 0 = off, 1 = on but nothing connected, 2 = connected / active. */
data class DeviceState(
    val tailscale: Boolean = false,
    val vpn: Boolean = false,
    val bluetooth: Int = 0,
    val network: String = "",      // "5G", "4G+", "4G", "3G", "2G", "" = no service
    val mobileData: Boolean = false,
    val signal: Int = 0,           // 0 to 4
    val wifi: Int = 0,
)

/**
 * Reads phone state through official Android APIs (no notification reading).
 * Tailscale is recognised by its VPN address: 100.64.0.0/10 or fd7a:115c:a1e0::/48.
 */
class DeviceStateReader(private val ctx: Context, private val onChange: (DeviceState) -> Unit) {

    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val wm = ctx.getSystemService(WifiManager::class.java)
    private val tm = ctx.getSystemService(TelephonyManager::class.java)
    private val bt: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())

    private var signal = 0
    private var network = ""
    private var last: DeviceState? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) = refresh()
        override fun onLost(n: Network) = refresh()
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) = refresh()
    }

    // A new callback on every start: reusing the old one after a pause fails silently.
    private fun newTelephonyCallback() = object : TelephonyCallback(),
        TelephonyCallback.SignalStrengthsListener, TelephonyCallback.DisplayInfoListener {
        override fun onSignalStrengthsChanged(s: SignalStrength) {
            signal = s.level
            // No type yet (started on Wi-Fi): infer it from the signal measurement.
            if (network.isEmpty()) network = typeFromSignal(s)
            refresh()
        }
        override fun onDisplayInfoChanged(d: TelephonyDisplayInfo) {
            // Android briefly reports "unknown" (mostly on Wi-Fi): keep the last type while there is signal.
            val n = networkName(d)
            if (n.isNotEmpty() || signal == 0) network = n
            refresh()
        }
    }
    private var telephonyCallback: TelephonyCallback? = null
    private var running = false

    // Bluetooth sends no updates without permission: poll every 3 s while the screen is up.
    private val poll = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 3000) }
    }

    fun start() {
        if (running) return
        running = true
        val all = NetworkRequest.Builder()
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) // include VPN
            .build()
        runCatching { cm.registerNetworkCallback(all, networkCallback) }
        tm.signalStrength?.let { ss -> signal = ss.level; if (network.isEmpty()) network = runCatching { typeFromSignal(ss) }.getOrDefault("") }
        val r = newTelephonyCallback()
        telephonyCallback = r
        runCatching { tm.registerTelephonyCallback(ctx.mainExecutor, r) }
            .onFailure { android.util.Log.w("tozen", "telephony callback refused", it) }
        main.post(poll)
    }

    fun stop() {
        if (!running) return
        running = false
        runCatching { cm.unregisterNetworkCallback(networkCallback) }
        telephonyCallback?.let { r -> runCatching { tm.unregisterTelephonyCallback(r) } }
        telephonyCallback = null
        main.removeCallbacks(poll)
    }

    /** Network type from the signal measurement (no permission needed): the highest one present. */
    private fun typeFromSignal(s: SignalStrength): String {
        val l = s.cellSignalStrengths
        return when {
            l.any { it is android.telephony.CellSignalStrengthNr } -> "5G"
            l.any { it is android.telephony.CellSignalStrengthLte } -> "4G"
            l.any { it is android.telephony.CellSignalStrengthWcdma || it is android.telephony.CellSignalStrengthTdscdma } -> "3G"
            l.any { it is android.telephony.CellSignalStrengthGsm } -> "2G"
            else -> ""
        }
    }

    private fun networkName(d: TelephonyDisplayInfo): String = when (d.overrideNetworkType) {
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> "5G"
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_CA,
        TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_LTE_ADVANCED_PRO -> "4G+"
        else -> when (d.networkType) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G"
            TelephonyManager.NETWORK_TYPE_LTE -> "4G"
            TelephonyManager.NETWORK_TYPE_HSPAP, TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_HSDPA, TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
            TelephonyManager.NETWORK_TYPE_EDGE, TelephonyManager.NETWORK_TYPE_GPRS -> "2G"
            else -> ""
        }
    }

    private fun isTailscale(n: Network): Boolean {
        val lp = cm.getLinkProperties(n) ?: return false
        return lp.linkAddresses.any { la ->
            when (val a = la.address) {
                is Inet4Address -> a.address[0].toInt() and 0xFF == 100 &&
                    (a.address[1].toInt() and 0xFF) in 64..127
                is Inet6Address -> a.address.take(6).map { it.toInt() and 0xFF } ==
                    listOf(0xfd, 0x7a, 0x11, 0x5c, 0xa1, 0xe0)
                else -> false
            }
        }
    }

    private fun readBluetooth(): Int {
        val a = bt ?: return 0
        if (!a.isEnabled) return 0
        if (ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return 1
        val connected = runCatching {
            listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, BluetoothProfile.LE_AUDIO, BluetoothProfile.HEARING_AID)
                .any { a.getProfileConnectionState(it) == BluetoothProfile.STATE_CONNECTED }
        }.getOrDefault(false)
        return if (connected) 2 else 1
    }

    @Suppress("DEPRECATION") // allNetworks: simple and enough here
    fun refresh() {
        var vpn = false; var ts = false; var wifiUp = false; var mobile = false
        for (n in cm.allNetworks) {
            val c = cm.getNetworkCapabilities(n) ?: continue
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) { vpn = true; if (isTailscale(n)) ts = true }
            else if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) wifiUp = true
            else if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) mobile = true
        }
        val e = DeviceState(
            tailscale = ts, vpn = vpn, bluetooth = readBluetooth(),
            network = network, mobileData = mobile, signal = signal,
            wifi = if (wifiUp) 2 else if (wm?.isWifiEnabled == true) 1 else 0,
        )
        if (e != last) { last = e; main.post { onChange(e) } }
    }
}
