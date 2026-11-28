package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.database.entity.FolderStateEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderSyncPlanTest {
    private fun state(validity: Long? = 7, next: Long? = 100, modSeq: Long? = 500) =
        FolderStateEntity("a", "INBOX", uidValidity = validity, uidNext = next, highestModSeq = modSeq)

    @Test
    fun `first sync or a rebuilt folder starts from scratch`() {
        assertEquals(FolderSyncPlan.Full, FolderSyncPlan.decide(null, FolderStatus(7, 100, 500)))
        assertEquals(FolderSyncPlan.Full, FolderSyncPlan.decide(state(validity = null), FolderStatus(7, 100, 500)))
        assertEquals(FolderSyncPlan.Full, FolderSyncPlan.decide(state(validity = 6), FolderStatus(7, 100, 500)))
    }

    @Test
    fun `same MODSEQ and no new mail skips the folder`() {
        assertEquals(FolderSyncPlan.Unchanged, FolderSyncPlan.decide(state(), FolderStatus(7, 100, 500)))
    }

    @Test
    fun `a higher MODSEQ asks only for what changed`() {
        assertEquals(FolderSyncPlan.ChangedSince(500), FolderSyncPlan.decide(state(), FolderStatus(7, 100, 512)))
        // New mail with an unchanged MODSEQ shouldn't happen, but is still fetched.
        assertEquals(FolderSyncPlan.ChangedSince(500), FolderSyncPlan.decide(state(), FolderStatus(7, 101, 500)))
    }

    @Test
    fun `without CONDSTORE every known message is compared`() {
        assertEquals(FolderSyncPlan.CompareAll, FolderSyncPlan.decide(state(modSeq = null), FolderStatus(7, 100, 500)))
        assertEquals(FolderSyncPlan.CompareAll, FolderSyncPlan.decide(state(), FolderStatus(7, 100, null)))
    }

    @Test
    fun `a MODSEQ that went backwards isn't trusted`() {
        assertEquals(FolderSyncPlan.CompareAll, FolderSyncPlan.decide(state(), FolderStatus(7, 100, 400)))
    }
}
