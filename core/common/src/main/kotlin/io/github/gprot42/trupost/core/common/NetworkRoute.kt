package io.github.gprot42.trupost.core.common

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * Where the app's own connections go: straight out, or through an HTTP CONNECT proxy such as Orbot's Tor tunnel.
 *
 * Every connection the app opens itself asks here first: the Gmail and Outlook APIs, IMAP and SMTP, sign-in
 * token refreshes, unsubscribe links, the AI providers and remote images. While a proxy is set it is the only
 * way out: if the proxy isn't running, connections fail instead of going direct.
 *
 * An HTTP CONNECT proxy rather than SOCKS, because CONNECT carries the server's name to the proxy: with SOCKS
 * the mail library would look up the mail server's address itself first, telling the local network which mail
 * service you use.
 */
object NetworkRoute {
    data class Via(val host: String, val port: Int) {
        override fun toString() = "$host:$port"
    }

    private val _current = MutableStateFlow<Via?>(null)

    /** The proxy in use, or null for direct connections. Changing it makes long-lived connections reconnect. */
    val current: StateFlow<Via?> = _current.asStateFlow()

    fun set(via: Via?) {
        _current.value = via
    }

    /** True once message views (WebView) are confirmed to go the same way; the app sets it. */
    @Volatile
    var webContentRouted: Boolean = false

    /** Whether a message view may load remote content at all: always when direct, only once routed otherwise. */
    fun webContentAllowed(): Boolean = _current.value == null || webContentRouted

    /** The proxy as Java's networking classes take it; [Proxy.NO_PROXY] when direct. */
    fun javaProxy(): Proxy = _current.value?.let { Proxy(Proxy.Type.HTTP, InetSocketAddress(it.host, it.port)) } ?: Proxy.NO_PROXY

    /**
     * For HTTP clients that pick a proxy per connection, so a change applies to the next request. One choice only,
     * never a fallback to direct.
     */
    val proxySelector: ProxySelector = object : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> = listOf(javaProxy())

        override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
    }

    /** The mail library's settings for [protocols] (imap, imaps, smtp, smtps): its own CONNECT proxy support. */
    fun mailProperties(protocols: Collection<String>): Map<String, String> {
        val via = _current.value ?: return emptyMap()
        return protocols.flatMap { p -> listOf("mail.$p.proxy.host" to via.host, "mail.$p.proxy.port" to via.port.toString()) }.toMap()
    }
}
