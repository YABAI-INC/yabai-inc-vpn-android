package com.yabaiinc.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import com.yabaiinc.vpn.engine.Guard
import com.yabaiinc.vpn.engine.Line
import com.yabaiinc.vpn.engine.Profile
import com.yabaiinc.vpn.engine.Tunnel
import com.yabaiinc.vpn.engine.TunnelError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.net.UnknownHostException

/** What the controller wants from Android. Used on the main thread, except as a [Guard]. */
class Phone(private val context: Context) : Device, Guard {
    override val network = MutableStateFlow<String?>(null)
    val service = MutableStateFlow<VpnConnection?>(null)
    val traffic = Traffic()

    /** Set while the app is on the screen, as only then the user can be asked. */
    var askUser: (() -> Unit)? = null
    private var answer: CompletableDeferred<Boolean>? = null

    @Volatile private var outside: Network? = null
    private var link: AndroidLink? = null
    private val ours = MutableStateFlow(emptyList<String>()) // Our addresses, once Android uses them.

    init {
        watchNetworks()
    }

    // -- Device -------------------------------------------------------------

    override suspend fun begin(): Boolean {
        if (!allowed()) return false
        try {
            context.startForegroundService(Intent(context, VpnConnection::class.java).setAction(VpnConnection.START))
        } catch (_: IllegalStateException) { // Newer Androids refuse this from the background.
            return false
        }
        return withTimeoutOrNull(10_000) { service.first { it != null } } != null
    }

    /** Whether Android lets us be the VPN, for which it asks the user once. */
    private suspend fun allowed(): Boolean {
        if (VpnService.prepare(context) == null) return true
        val ask = askUser ?: return false
        val waiting = CompletableDeferred<Boolean>()
        answer = waiting
        ask()
        return waiting.await()
    }

    fun answered(yes: Boolean) {
        answer?.complete(yes)
        answer = null
    }

    override suspend fun dial(profile: Profile): Line = Tunnel(profile, this).apply { open() }

    override suspend fun carry(line: Line) {
        val service = service.value ?: throw TunnelError(NOT_ALLOWED)
        line as Tunnel
        // The new one takes over before the old one is closed, so that nothing gets past the VPN.
        val old = link
        traffic.reset()
        link = withContext(Dispatchers.IO) { AndroidLink.open(service, line, traffic) } ?: throw TunnelError(NOT_ALLOWED)
        // Only a moment later does everything really go there.
        withTimeoutOrNull(3000) { ours.first { line.address in it } }
        withContext(Dispatchers.IO) { old?.close() }
    }

    override fun end() {
        link?.close()
        link = null
        service.value?.ended()
    }

    override fun notify(event: Event) {
        if (event == Event.GIVEN_UP && askUser == null) service.value?.warn(Controller.LOST)
    }

    // -- Guard --------------------------------------------------------------

    override fun find(host: String): InetAddress {
        val found = outside?.getAllByName(host) ?: InetAddress.getAllByName(host)
        return found.firstOrNull { it is Inet4Address } ?: throw UnknownHostException(host)
    }

    override fun keepOutside(socket: Socket) {
        if (!socket.isBound) socket.bind(null) // Before that it does not exist for Android.
        if (service.value?.protect(socket) != true) throw IOException("not allowed outside the VPN")
    }

    override fun keepOutside(socket: DatagramSocket) {
        if (service.value?.protect(socket) != true) throw IOException("not allowed outside the VPN")
    }

    // -- the network outside the VPN ----------------------------------------

    private fun watchNetworks() {
        val seen = HashMap<Network, NetworkCapabilities>()

        /** Which one Android uses: one that works, and rather Wi-Fi than mobile data. */
        fun worth(network: Network): Int {
            val about = seen.getValue(network)
            return (if (about.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 4 else 0) +
                (if (about.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) 0 else 2) +
                (if (network == outside) 1 else 0)
        }

        fun choose() {
            outside = seen.keys.maxByOrNull(::worth)
            network.value = outside?.toString()
        }

        val request = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, about: NetworkCapabilities) {
                seen[network] = about
                choose()
            }

            override fun onLost(network: Network) {
                seen.remove(network)
                choose()
            }
        }
        val vpn = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN).build()
        val vpnCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, about: LinkProperties) {
                ours.value = about.linkAddresses.mapNotNull { it.address.hostAddress }
            }

            override fun onLost(network: Network) {
                ours.value = emptyList()
            }
        }
        val main = Handler(Looper.getMainLooper())
        context.getSystemService(ConnectivityManager::class.java).run {
            registerNetworkCallback(request, callback, main)
            registerNetworkCallback(vpn, vpnCallback, main)
        }
    }

    private companion object {
        const val NOT_ALLOWED = "Android did not allow the VPN connection."
    }
}
