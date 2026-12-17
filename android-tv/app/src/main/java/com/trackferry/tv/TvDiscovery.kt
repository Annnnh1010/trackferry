package com.trackferry.tv

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import okhttp3.HttpUrl
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow

/** A server found on the network: [name] is what to show (the NAS's own name), [service] keeps it unique. */
internal data class Discovered(val service: String, val address: HttpUrl, val pin: String?, val name: String = "", val version: String = "") {
    val title: String get() = name.ifBlank { "TrackFerry" }
}
internal data class Scan(val servers: List<Discovered> = emptyList(), val failed: Boolean = false)

@Suppress("DEPRECATION")
private fun addressesOf(info: NsdServiceInfo): List<java.net.InetAddress> =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) info.hostAddresses else listOfNotNull(info.host)

/** Legacy NSD resolves one service at a time. Serialize callbacks and keep only services still present. */
@Suppress("DEPRECATION")
internal fun discover(context: Context) = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val main = Handler(Looper.getMainLooper())
    val found = linkedMapOf<String, NsdServiceInfo>()
    val resolved = linkedMapOf<String, Discovered>()
    val pending = ArrayDeque<String>()
    var busy = false
    var closed = false
    fun publish() = trySend(Scan(resolved.values.sortedWith(compareBy({ it.title }, { it.service }))))
    fun next() {
        if (closed || busy) return
        val name = pending.removeFirstOrNull() ?: return
        val info = found[name]
        if (info == null) { next(); return }
        busy = true
        val done = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) { main.post { busy = false; next() } }
            override fun onServiceResolved(info: NsdServiceInfo) {
                main.post {
                    if (!closed && found[name] != null) {
                        val address = runCatching { HttpUrl.Builder().scheme("https").host(pickLanHost(addressesOf(info), localIpv4Networks())!!).port(info.port).build() }.getOrNull()
                        val attrs = info.attributes
                        if (address != null && attrs["protocol"]?.decodeToString() == "1") {
                            resolved[name] = Discovered(name, address, attrs["id"]?.decodeToString(),
                                attrs["name"]?.decodeToString()?.trim().orEmpty().take(40), attrs["version"]?.decodeToString()?.trim().orEmpty().take(20))
                            publish()
                        }
                    }
                    busy = false
                    next()
                }
            }
        }
        try { nsd.resolveService(info, done) } catch (_: IllegalArgumentException) { busy = false; next() }
    }
    val listener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, code: Int) { trySend(Scan(failed = true)) }
        override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        override fun onServiceFound(info: NsdServiceInfo) {
            main.post {
                if (closed || info.serviceName in found || found.size >= 32) return@post
                found[info.serviceName] = info
                pending.addLast(info.serviceName)
                next()
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            main.post { found.remove(info.serviceName); resolved.remove(info.serviceName); publish() }
        }
    }
    try { nsd.discoverServices("_trackferry._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) }
    catch (_: RuntimeException) { trySend(Scan(failed = true)) }
    awaitClose { main.post { closed = true; runCatching { nsd.stopServiceDiscovery(listener) } } }
}

/** 本机各网卡的 IPv4 网段：地址 + 前缀长度。 */
internal fun localIpv4Networks(): List<Pair<ByteArray, Int>> = runCatching {
    java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.interfaceAddresses }
        .mapNotNull { a -> (a.address as? java.net.Inet4Address)?.let { it.address to a.networkPrefixLength.toInt() } }
}.getOrDefault(emptyList())

/**
 * 一台服务器可能报出好几个地址（主机网络模式下还有 docker0 的 172.17.0.1 这类容器网桥），
 * 挑一个本机连得上的：先找和本机同网段的 IPv4，再按 192.168 / 10 / 其他 IPv4 的顺序，
 * 172.16–31 段（容器网桥常用）排在最后，最后才用不带网卡后缀的 IPv6。
 */
internal fun pickLanHost(addresses: List<java.net.InetAddress>, local: List<Pair<ByteArray, Int>>): String? {
    val v4 = addresses.filterIsInstance<java.net.Inet4Address>().filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
    fun sameNet(ip: ByteArray) = local.any { (net, prefix) ->
        prefix in 1..32 && (0 until 32).take(prefix).all { bit ->
            val i = bit / 8; val m = 0x80 ushr (bit % 8)
            (ip[i].toInt() and m) == (net[i].toInt() and m)
        }
    }
    fun rank(ip: ByteArray): Int {
        val a = ip[0].toInt() and 0xFF; val b = ip[1].toInt() and 0xFF
        return when {
            sameNet(ip) -> 0
            a == 192 && b == 168 -> 1
            a == 10 -> 2
            a == 172 && b in 16..31 -> 4
            else -> 3
        }
    }
    return v4.minByOrNull { rank(it.address) }?.hostAddress
        ?: addresses.firstOrNull { !it.isLinkLocalAddress && !it.isLoopbackAddress }?.hostAddress?.substringBefore('%')
}
