package cn.freeplayer.mini.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

/** Small connectivity helper used to honour the "preload on Wi-Fi only" setting. */
object NetworkState {
    fun isUnmetered(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    fun isOnline(context: Context): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * Identity of the current default network. Signed media URLs may be bound
     * to the requesting IP, so a new key means previously resolved play plans
     * must not be reused.
     */
    fun key(context: Context): String {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return ""
        val network = manager.activeNetwork ?: return ""
        val caps = manager.getNetworkCapabilities(network) ?: return ""
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return ""
        val transports = buildList {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cell")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("eth")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("bt")
        }.joinToString("+")
        return "${network.networkHandle}:$transports"
    }
}

/** Tracks the current network and reports only real default-network transitions. */
internal class NetworkChangeGate(initial: String = "") {
    var current: String = initial
        private set

    fun update(next: String): Boolean {
        if (next == current) return false
        current = next
        return true
    }
}

/**
 * Debounced ConnectivityManager callback. Network callbacks fire several
 * times for one handover (available/capabilities/lost), so the gate ignores
 * duplicates and only notifies after the default network has settled.
 */
class NetworkChangeWatcher(context: Context, private val onChanged: () -> Unit) {
    private val appContext = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val gate = NetworkChangeGate()
    private var started = false
    private val check = Runnable {
        if (!started) return@Runnable
        val next = NetworkState.key(appContext)
        if (next.isNotEmpty() && gate.update(next)) onChanged()
        else gate.update(next)
    }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = schedule()
        override fun onLost(network: Network) = schedule()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = schedule()
    }

    private fun schedule() {
        handler.removeCallbacks(check)
        handler.postDelayed(check, DEBOUNCE_MS)
    }

    fun start() {
        if (started) return
        gate.update(NetworkState.key(appContext))
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        started = true
        runCatching { manager.registerDefaultNetworkCallback(callback) }
    }

    fun stop() {
        handler.removeCallbacks(check)
        if (!started) return
        started = false
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { manager.unregisterNetworkCallback(callback) }
    }

    companion object {
        private const val DEBOUNCE_MS = 600L
    }
}
