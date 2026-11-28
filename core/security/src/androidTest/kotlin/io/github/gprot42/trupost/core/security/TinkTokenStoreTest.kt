package io.github.gprot42.trupost.core.security

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TinkTokenStoreTest {
    private val store = TinkTokenStore(ApplicationProvider.getApplicationContext())

    @Test
    fun roundTripsAndRemoves() = runTest {
        store.put("acct-1", "refresh-token-value")
        assertEquals("refresh-token-value", store.get("acct-1"))
        store.remove("acct-1")
        assertNull(store.get("acct-1"))
    }

    @Test
    fun secretsAreIsolatedPerAccount() = runTest {
        store.put("acct-a", "aaa")
        store.put("acct-b", "bbb")
        assertEquals("aaa", store.get("acct-a"))
        assertEquals("bbb", store.get("acct-b"))
        assertNull(store.get("acct-c"))
    }
}
