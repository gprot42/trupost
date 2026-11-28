package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.database.entity.FolderStateEntity

/** How much work a folder needs this sync, decided from what we stored last time and the server's STATUS. */
sealed interface FolderSyncPlan {
    /** First sync, or the server rebuilt the folder (UIDVALIDITY changed): fetch the window from scratch. */
    data object Full : FolderSyncPlan

    /** CONDSTORE says nothing changed and no mail arrived: skip the folder entirely. */
    data object Unchanged : FolderSyncPlan

    /** CONDSTORE: ask only for what changed since [modSeq], then fetch any new mail. */
    data class ChangedSince(val modSeq: Long) : FolderSyncPlan

    /** No CONDSTORE: compare flags of every known message, then fetch any new mail. */
    data object CompareAll : FolderSyncPlan

    companion object {
        fun decide(state: FolderStateEntity?, status: FolderStatus): FolderSyncPlan {
            if (state?.uidValidity == null || state.uidValidity != status.uidValidity) return Full
            val before = state.highestModSeq
            val now = status.highestModSeq
            return when {
                now == null || before == null -> CompareAll
                // Expunges and flag changes raise HIGHESTMODSEQ too (RFC 7162 §3.1.2), so equal means untouched.
                now == before && status.uidNext == state.uidNext -> Unchanged
                // A lower value than before shouldn't happen; don't trust it.
                now < before -> CompareAll
                else -> ChangedSince(before)
            }
        }
    }
}
