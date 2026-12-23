package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.SyncTiming
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.DraftDao
import io.github.gprot42.trupost.core.database.entity.DraftEntity
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.html.ComposeHtml
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.mime.DraftMime
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.RemoteDraft
import io.github.gprot42.trupost.core.sync.ServerDrafts
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Works out what a look at the server's drafts means for the drafts on this device. Pure, so it can be tested. */
object DraftSyncPlan {
    /** A draft on this device, as far as syncing cares. */
    data class Local(
        val id: String,
        val remoteId: String?,
        val remoteVersion: String?,
        /** Still a draft (not queued, scheduled or sending). */
        val isDraft: Boolean,
        /** Edited here since it was last uploaded. */
        val ahead: Boolean,
        /** Open on the compose screen. */
        val open: Boolean,
    )

    data class Plan(
        /** New on the server (written elsewhere): bring in. */
        val bringIn: List<RemoteDraft> = emptyList(),
        /** Changed on the server and untouched here: take the server's version. Local ID to server draft. */
        val refresh: List<Pair<String, RemoteDraft>> = emptyList(),
        /** Gone from the server (sent or discarded elsewhere) and untouched here: remove. */
        val remove: List<String> = emptyList(),
        /** Gone from the server but edited here since: keep, and upload again as a new draft. */
        val uploadAgain: List<String> = emptyList(),
    )

    fun plan(local: List<Local>, remote: List<RemoteDraft>): Plan {
        val known = local.filter { it.remoteId != null }.associateBy { it.remoteId }
        val onServer = remote.map { it.remoteId }.toSet()
        // What this device edited, has open, or is about to send always wins over the server's copy.
        val untouched = { d: Local -> d.isDraft && !d.ahead && !d.open }
        val gone = local.filter { it.isDraft && !it.open && it.remoteId != null && it.remoteId !in onServer }
        return Plan(
            bringIn = remote.filter { it.remoteId !in known },
            refresh = remote.mapNotNull { r -> known[r.remoteId]?.takeIf { untouched(it) && it.remoteVersion != r.version }?.let { it.id to r } },
            remove = gone.filterNot { it.ahead }.map { it.id },
            uploadAgain = gone.filter { it.ahead }.map { it.id },
        )
    }
}

/**
 * Keeps drafts in step with the server's Drafts: uploads what's written here, and brings in drafts written in other
 * mail apps. Providers without server drafts (or a server without a Drafts folder) are left alone.
 */
@Singleton
class DraftSync @Inject constructor(
    private val draftDao: DraftDao,
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
    private val drafts: DraftRepository,
) {
    /** One upload or pull at a time: a pull must never see a half-finished upload as a draft from elsewhere. */
    private val lock = Mutex()

    /** Uploads the draft if it changed since the last upload. Throws on network trouble (the caller retries). */
    suspend fun push(draftId: String) = lock.withLock {
        val row = draftDao.get(draftId) ?: return@withLock
        val d = row.draft
        if (d.status != DraftEntity.STATUS_DRAFT || !d.isAheadOfServer) return@withLock
        val account = accountDao.get(d.accountId)?.toModel()?.takeUnless { it.needsReauth } ?: return@withLock
        val engine = engines.forAccount(account) as? ServerDrafts ?: return@withLock
        if (drafts.isEncrypted(d)) {
            // An encrypted message is never put on the server before it is sealed for its recipients. If an
            // earlier, unencrypted version was uploaded, take that copy down. If that fails, this throws and is
            // tried again: the copy is forgotten only once it is gone.
            d.remoteId?.let { old ->
                engine.deleteDraft(account, old)
                draftDao.setRemote(draftId, null, null, d.updatedAtMillis)
            }
            return@withLock
        }
        val saved = engine.saveDraft(account, drafts.outgoing(row, account), replaces = d.remoteId) ?: return@withLock
        // Discarded or sent while it uploaded: don't leave the copy behind.
        if (draftDao.setRemote(draftId, saved.remoteId, saved.version, d.updatedAtMillis) == 0) {
            runCatching { engine.deleteDraft(account, saved.remoteId) }
        }
    }

    /** [pull] for every signed-in account. Drafts are a nicety: trouble with one account is logged, nothing more. */
    suspend fun pullAll() {
        accountDao.getAll().map { it.toModel() }.filterNot { it.needsReauth }.forEach { account ->
            runCatching { pull(account) }.onFailure {
                MailLog.w(TAG, "drafts sync failed", it)
                SyncTiming.note("drafts ${account.provider} failed ${it.javaClass.simpleName}")
            }
        }
    }

    /** Looks at the server's drafts and brings this device in line (see [DraftSyncPlan]). */
    suspend fun pull(account: Account) = lock.withLock {
        val engine = engines.forAccount(account) as? ServerDrafts ?: return@withLock
        val remote = engine.listDrafts(account) ?: return@withLock SyncTiming.note("drafts ${account.provider} no drafts folder")
        val local = draftDao.forAccount(account.id.value)
        val plan = DraftSyncPlan.plan(
            local.map {
                DraftSyncPlan.Local(it.id, it.remoteId, it.remoteVersion, it.status == DraftEntity.STATUS_DRAFT, it.isAheadOfServer, drafts.isOpen(it.id))
            },
            remote,
        )
        SyncTiming.note(
            "drafts ${account.provider} server=${remote.size} here=${local.size} new=${plan.bringIn.size} " +
                "changed=${plan.refresh.size} gone=${plan.remove.size}",
        )
        // An unencrypted copy that couldn't be taken down when encryption was turned on: try again.
        local.filter { it.remoteId != null && it.status == DraftEntity.STATUS_DRAFT && drafts.isEncrypted(it) }
            .forEach { drafts.scheduleUpload(it.id) }
        plan.remove.forEach { drafts.deleteLocal(it) }
        plan.uploadAgain.forEach {
            draftDao.setRemote(it, null, null, 0)
            drafts.scheduleUpload(it)
        }
        val byId = local.associateBy { it.id }
        plan.bringIn.forEach { r -> bringIn(engine, account, r, existing = null) }
        plan.refresh.forEach { (id, r) -> bringIn(engine, account, r, existing = byId[id]) }
    }

    private suspend fun bringIn(engine: ServerDrafts, account: Account, remote: RemoteDraft, existing: DraftEntity?) {
        val parsed = runCatching { engine.fetchDraft(account, remote.remoteId)?.let(DraftMime::parse) }
            .onFailure { MailLog.w(TAG, "could not read a server draft", it) }
            .getOrNull() ?: return SyncTiming.note("drafts ${account.provider} could not read one")
        val now = parsed.dateMillis ?: System.currentTimeMillis()
        val alias = account.aliases.firstOrNull { it.address.equals(parsed.from, ignoreCase = true) }
        val base = existing ?: DraftEntity(id = UUID.randomUUID().toString(), accountId = account.id.value, updatedAtMillis = now)
        val draft = base.copy(
            toLine = parsed.to,
            ccLine = parsed.cc,
            bccLine = parsed.bcc,
            subject = parsed.subject,
            body = (parsed.text ?: parsed.html?.let(HtmlSanitizer::toPlainText)).orEmpty().replace("\r\n", "\n").trimEnd(),
            bodyHtml = parsed.html?.let(ComposeHtml::fromForeign),
            inReplyToHeader = parsed.inReplyTo,
            referencesHeader = parsed.references,
            fromAlias = alias?.let { a -> a.formatted() },
            updatedAtMillis = now,
            uploadedAtMillis = now,
            remoteId = remote.remoteId,
            remoteVersion = remote.version,
        )
        draftDao.upsert(draft)
        drafts.replaceAttachments(draft.id, parsed.attachments)
    }

    /** Removes a server copy. Throws on network trouble (the caller retries). */
    suspend fun deleteRemote(accountId: String, remoteId: String) = lock.withLock {
        val account = accountDao.get(accountId)?.toModel() ?: return@withLock
        (engines.forAccount(account) as? ServerDrafts)?.deleteDraft(account, remoteId)
    }

    private companion object {
        const val TAG = "DraftSync"
    }
}

/** Uploads one draft a few seconds after its last edit. */
@HiltWorker
class DraftUploadWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val draftSync: DraftSync,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = draftWork(runAttemptCount) { draftSync.push(inputData.getString(KEY_DRAFT_ID) ?: return@draftWork) }

    companion object {
        const val KEY_DRAFT_ID = "draftId"
    }
}

/** Removes the server copy of a draft that was sent or discarded. */
@HiltWorker
class DraftRemoteDeleteWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val draftSync: DraftSync,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = draftWork(runAttemptCount) {
        val account = inputData.getString(KEY_ACCOUNT_ID) ?: return@draftWork
        draftSync.deleteRemote(account, inputData.getString(KEY_REMOTE_ID) ?: return@draftWork)
    }

    companion object {
        const val KEY_ACCOUNT_ID = "accountId"
        const val KEY_REMOTE_ID = "remoteId"
    }
}

private const val MaxDraftAttempts = 5

/** Network trouble is retried a few times; anything retrying can't fix is dropped (the draft stays on this device). */
@Suppress("TooGenericExceptionCaught") // any failure here means "try again later", whatever the provider threw
private suspend fun draftWork(attempt: Int, block: suspend () -> Unit): Result = try {
    block()
    Result.success()
} catch (e: ReauthRequiredException) {
    MailLog.w("DraftSync", "sign-in needed before drafts can sync", e)
    Result.success()
} catch (e: PermanentFailureException) {
    MailLog.w("DraftSync", "server refused a draft", e)
    Result.success()
} catch (e: Exception) {
    MailLog.w("DraftSync", "draft sync failed", e)
    if (attempt < MaxDraftAttempts) Result.retry() else Result.success()
}
