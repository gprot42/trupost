package io.github.gprot42.trupost.core.common

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI

class NetworkRouteTest {
    @After
    fun reset() = NetworkRoute.set(null)

    @Test
    fun `direct when no proxy is set`() {
        assertEquals(listOf(Proxy.NO_PROXY), NetworkRoute.proxySelector.select(URI("https://gmail.googleapis.com/")))
        assertTrue(NetworkRoute.mailProperties(listOf("imaps", "smtps")).isEmpty())
    }

    @Test
    fun `with a proxy, it is the only way out, for web requests and for mail`() {
        NetworkRoute.set(NetworkRoute.Via("127.0.0.1", 8118))
        val chosen = NetworkRoute.proxySelector.select(URI("https://graph.microsoft.com/"))
        assertEquals(1, chosen.size)
        assertEquals(Proxy.Type.HTTP, chosen.single().type())
        assertEquals(8118, (chosen.single().address() as InetSocketAddress).port)
        assertEquals(
            mapOf(
                "mail.imaps.proxy.host" to "127.0.0.1", "mail.imaps.proxy.port" to "8118",
                "mail.smtp.proxy.host" to "127.0.0.1", "mail.smtp.proxy.port" to "8118",
            ),
            NetworkRoute.mailProperties(listOf("imaps", "smtp")),
        )
    }
}
