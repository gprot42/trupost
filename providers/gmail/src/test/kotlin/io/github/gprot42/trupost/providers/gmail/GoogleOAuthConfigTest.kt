package io.github.gprot42.trupost.providers.gmail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GoogleOAuthConfigTest {
    @Test
    fun `the redirect address is the client ID turned around`() {
        val config = GoogleOAuthConfig("1234567-abcdef.apps.googleusercontent.com")
        assertTrue(config.isConfigured)
        assertEquals("com.googleusercontent.apps.1234567-abcdef", config.redirectScheme)
        assertEquals("com.googleusercontent.apps.1234567-abcdef:/oauth2redirect", config.redirectUri)
    }

    @Test
    fun `a blank or malformed client ID switches the browser route off`() {
        assertFalse(GoogleOAuthConfig("").isConfigured)
        assertFalse(GoogleOAuthConfig("not-a-client-id").isConfigured)
        assertFalse(GoogleOAuthConfig(".apps.googleusercontent.com").isConfigured)
    }
}
