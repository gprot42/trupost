package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.data.DraftSyncPlan.Local
import io.github.gprot42.trupost.core.sync.RemoteDraft
import org.junit.Assert.assertEquals
import org.junit.Test

class DraftSyncPlanTest {
    private fun local(id: String, remoteId: String?, version: String? = "v1", isDraft: Boolean = true, ahead: Boolean = false, open: Boolean = false) =
        Local(id, remoteId, version, isDraft, ahead, open)

    @Test
    fun `nothing to do when both sides match`() {
        val plan = DraftSyncPlan.plan(listOf(local("a", "r1")), listOf(RemoteDraft("r1", "v1")))
        assertEquals(DraftSyncPlan.Plan(), plan)
    }

    @Test
    fun `a draft written elsewhere is brought in, once`() {
        val remote = listOf(RemoteDraft("r1", "v1"), RemoteDraft("r2", "v1"))
        assertEquals(listOf(RemoteDraft("r2", "v1")), DraftSyncPlan.plan(listOf(local("a", "r1")), remote).bringIn)
        // Waiting to be sent: still known, so not brought in a second time.
        assertEquals(emptyList<RemoteDraft>(), DraftSyncPlan.plan(listOf(local("a", "r1"), local("b", "r2", isDraft = false)), remote).bringIn)
    }

    @Test
    fun `a draft never uploaded is left alone`() {
        assertEquals(DraftSyncPlan.Plan(), DraftSyncPlan.plan(listOf(local("a", null, null, ahead = true)), emptyList()))
    }

    @Test
    fun `edited elsewhere and untouched here takes the server's version`() {
        val remote = listOf(RemoteDraft("r1", "v2"))
        assertEquals(listOf("a" to RemoteDraft("r1", "v2")), DraftSyncPlan.plan(listOf(local("a", "r1")), remote).refresh)
    }

    @Test
    fun `what was edited here, is open, or is being sent is never overwritten`() {
        val remote = listOf(RemoteDraft("r1", "v2"))
        listOf(local("a", "r1", ahead = true), local("a", "r1", open = true), local("a", "r1", isDraft = false)).forEach {
            assertEquals(DraftSyncPlan.Plan(), DraftSyncPlan.plan(listOf(it), remote))
        }
    }

    @Test
    fun `gone from the server removes an untouched draft but keeps an edited one`() {
        val plan = DraftSyncPlan.plan(listOf(local("clean", "r1"), local("edited", "r2", ahead = true)), emptyList())
        assertEquals(listOf("clean"), plan.remove)
        assertEquals(listOf("edited"), plan.uploadAgain)
    }

    @Test
    fun `gone from the server never touches an open draft or one being sent`() {
        val plan = DraftSyncPlan.plan(listOf(local("open", "r1", open = true), local("sending", "r2", isDraft = false)), emptyList())
        assertEquals(DraftSyncPlan.Plan(), plan)
    }
}
