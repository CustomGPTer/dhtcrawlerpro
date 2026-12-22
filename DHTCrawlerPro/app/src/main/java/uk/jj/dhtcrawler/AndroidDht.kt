// SPDX-License-Identifier: GPL-3.0-only
// DHT Crawler Pro – Copyright (C) 2026 Jonathan Jackson – torusapps.com
// Forks must keep the torusapps.com credit. See NOTICE.
package uk.jj.dhtcrawler

import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.Network
import android.net.NetworkCapabilities
import android.os.CancellationSignal
import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Keep the network handle together with the policy decision. Only the active
 * network is eligible. A VPN may report the underlying transports itself.
 * If Android omits them, never infer Wi-Fi from nearby non-default networks. */
internal data class DhtPath(val network: Network, val link: DhtLink) {
    companion object {
        fun read(n: Network, caps: NetworkCapabilities?): DhtPath? {
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)) return null
            return DhtPath(n, DhtLink(
                vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN),
                wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                cellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)))
        }

        fun current(cm: ConnectivityManager): DhtPath? = try {
            cm.activeNetwork?.let { read(it, cm.getNetworkCapabilities(it)) }
        } catch (_: Exception) { null }
    }
}

/** No process-wide network binding. Each worker receives one revocable route. */
internal class AndroidRoute(
    private val cm: ConnectivityManager,
    val path: DhtPath,
    private val allowance: Long = Long.MAX_VALUE,
    private val allowed: () -> Boolean
) : DhtRoute() {
    private val used = AtomicLong()
    override fun account(bytes: Long) {
        if (bytes > 0 && used.addAndGet(bytes) >= allowance) close()
    }
    override fun permitted() = allowed() && used.get() < allowance && DhtPath.current(cm) == path
    override fun bind(socket: DatagramSocket) = path.network.bindSocket(socket)
    override fun bind(socket: Socket) = path.network.bindSocket(socket)

    /** Android 10+ cancellation interrupts the resolver as well as the caller.
     * Never retry the name on the process default network. */
    override fun resolveHost(host: String): List<InetAddress> {
        val signal = CancellationSignal()
        val done = CountDownLatch(1)
        val task = register(Closeable { done.countDown(); signal.cancel() })
        var answer = emptyList<InetAddress>()
        try {
            verify()
            DnsResolver.getInstance().query(path.network, host, DnsResolver.TYPE_A,
                DnsResolver.FLAG_EMPTY, { it.run() }, signal,
                object : DnsResolver.Callback<List<InetAddress>> {
                    override fun onAnswer(addresses: List<InetAddress>, rcode: Int) {
                        if (rcode == 0) answer = addresses
                        done.countDown()
                    }
                    override fun onError(error: DnsResolver.DnsException) { done.countDown() }
                })
            return if (done.await(4, TimeUnit.SECONDS)) answer else emptyList()
        } finally { release(task) }
    }
}

/** Cancel in the callback, without waiting for a service tick or a database write.
 * Android warns against using synchronous connectivity queries inside callbacks. */
internal class RouteWatch(
    private val route: () -> AndroidRoute?,
    private val changed: () -> Unit = {}
) : ConnectivityManager.NetworkCallback() {
    @Volatile private var blocked: Network? = null
    @Volatile private var lost: Network? = null
    fun allows(n: Network) = n != blocked && n != lost
    override fun onAvailable(network: Network) {
        if (lost == network) lost = null
        route()?.let { if (it.path.network != network) it.close() }
        changed()
    }
    override fun onLost(network: Network) {
        lost = network
        route()?.let { if (it.path.network == network) it.close() }
        changed()
    }
    override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        route()?.let {
            if (it.path.network == network && it.path != DhtPath.read(network, capabilities)) it.close()
        }
        changed()
    }
    override fun onBlockedStatusChanged(network: Network, isBlocked: Boolean) {
        if (isBlocked) blocked = network else if (blocked == network) blocked = null
        if (isBlocked) route()?.let { if (it.path.network == network) it.close() }
        changed()
    }
}

object AndroidDht {
    private val active = ConcurrentHashMap<AtomicBoolean, AndroidRoute>()
    fun cancelAll() { active.keys.forEach { cancel(it) } }
    fun cancel(cancel: AtomicBoolean?) {
        if (cancel == null) return
        cancel.set(true)
        active[cancel]?.close()
    }
    private fun blocker(c: Context, path: DhtPath, requireVpn: Boolean) =
        path.link.blocker(requireVpn || CrawlerSettings.requireVpn(c), CrawlerSettings.allowMetered(c), false)

    fun warning(c: Context): String? {
        val path = DhtPath.current(c.getSystemService(ConnectivityManager::class.java))
            ?: return "No available internet connection."
        return blocker(c, path, false)
    }

    /** Re-evaluate after confirmation and pin the exact path for the entire lookup.
     * Even optional VPN users never fall back to a direct connection mid-check. */
    fun lookup(c: Context, hash: String, cancel: AtomicBoolean, requireVpn: Boolean = false): AvailabilityCheck.Result {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val path = DhtPath.current(cm) ?: throw IOException("No available internet connection.")
        blocker(c, path, requireVpn)?.let { throw IOException(it) }
        val watch = RouteWatch({ active[cancel] })
        val route = AndroidRoute(cm, path) {
            !cancel.get() && watch.allows(path.network) && blocker(c, path, requireVpn) == null
        }
        active[cancel] = route
        try {
            cm.registerDefaultNetworkCallback(watch)
            route.verify()
            return AvailabilityCheck.lookup(hash, cancel, route)
        } finally {
            active.remove(cancel, route)
            route.close()
            try { cm.unregisterNetworkCallback(watch) } catch (_: Exception) {}
        }
    }
}
