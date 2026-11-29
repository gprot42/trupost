package io.github.gprot42.trupost.providers.gmail

import io.github.gprot42.trupost.core.common.SyncTiming
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Protocol
import okhttp3.Response
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy

/**
 * Where a slow Gmail request spends its time: looking up the name, each connection attempt (IPv4 or IPv6 only,
 * never the address), failures, and the answer. Logged under [SyncTiming.TAG]; no URLs, tokens or content.
 */
internal class TimingEvents : EventListener() {
    private var start = 0L

    private fun since() = (System.nanoTime() - start) / SyncTiming.NANOS_PER_MS

    override fun callStart(call: Call) {
        start = System.nanoTime()
    }

    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        val v6 = inetAddressList.count { it is Inet6Address }
        SyncTiming.note("http dns ${since()}ms v4=${inetAddressList.size - v6} v6=$v6")
    }

    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        SyncTiming.note("http connect ${family(inetSocketAddress)} at ${since()}ms${if (proxy.type() != Proxy.Type.DIRECT) " via proxy" else ""}")
    }

    override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
        SyncTiming.note("http connect ${family(inetSocketAddress)} FAILED at ${since()}ms: ${ioe.javaClass.simpleName}")
    }

    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        SyncTiming.note("http connected ${family(inetSocketAddress)} at ${since()}ms")
    }

    override fun responseHeadersEnd(call: Call, response: Response) {
        SyncTiming.note("http answer ${response.code} at ${since()}ms")
    }

    override fun callFailed(call: Call, ioe: IOException) {
        SyncTiming.note("http failed at ${since()}ms: ${ioe.javaClass.simpleName}")
    }

    private fun family(a: InetSocketAddress) = if (a.address is Inet6Address) "v6" else "v4"
}
