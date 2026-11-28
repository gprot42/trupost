package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.NetworkRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkCheckTest {
    @Test
    fun `reads the check service's answer`() {
        assertTrue(NetworkCheck.isTor("""{"IsTor":true,"IP":"185.220.101.1"}"""))
        assertFalse(NetworkCheck.isTor("""{"IsTor":false,"IP":"203.0.113.7"}"""))
        assertFalse(NetworkCheck.isTor("<html>error</html>"))
    }

    @Test
    fun `each mode gives its route`() {
        assertNull(MailSettings().route())
        assertEquals(NetworkRoute.Via("127.0.0.1", 8118), MailSettings(proxyMode = ProxyMode.TOR).route())
        assertEquals(NetworkRoute.Via("10.0.0.2", 3128), MailSettings(proxyMode = ProxyMode.CUSTOM, proxyHost = "10.0.0.2", proxyPort = 3128).route())
    }
}
