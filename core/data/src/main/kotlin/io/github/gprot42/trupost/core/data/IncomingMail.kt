package io.github.gprot42.trupost.core.data

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.model.AccountId
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** What another app asked us to write: from a `mailto:` link or the Share sheet. */
data class ComposeRequest(
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val body: String = "",
    val files: List<Uri> = emptyList(),
)

/** Turns a [ComposeRequest] from another app into a draft, ready to open in compose. */
class IncomingMail @Inject constructor(
    @ApplicationContext private val context: Context,
    private val drafts: DraftRepository,
    private val accountDao: AccountDao,
    private val settings: SettingsRepository,
) {
    sealed interface Result {
        data class Draft(val draftId: String, val skippedFiles: Int) : Result
        data object NoAccount : Result
    }

    suspend fun createDraft(request: ComposeRequest): Result {
        val accounts = accountDao.getAll()
        val preferred = settings.current().defaultAccountId
        val account = accounts.firstOrNull { it.id == preferred } ?: accounts.firstOrNull() ?: return Result.NoAccount
        val draft = drafts.createNew(AccountId(account.id))
        val body = listOf(request.body.trim(), draft.body).filter { it.isNotEmpty() }.joinToString("\n")
        drafts.save(
            draft.id, draft.accountId,
            DraftRepository.Fields(
                to = request.to.joinToString(", "), cc = request.cc.joinToString(", "), bcc = request.bcc.joinToString(", "),
                subject = request.subject, body = body,
            ),
        )
        var skipped = 0
        for (uri in request.files) {
            if (!isSafeToAttach(uri)) {
                skipped++
                continue
            }
            runCatching { drafts.addAttachment(draft.id, uri) }.onFailure {
                MailLog.w(TAG, "could not attach shared file", it)
                skipped++
            }
        }
        return Result.Draft(draft.id, skipped)
    }

    /**
     * Only files another app offers through its own content provider. Refuses `file:` paths and this app's own
     * providers, so a hostile app can't "share" our private files (the mail database, cached attachments) into a
     * message you then send without noticing.
     */
    private fun isSafeToAttach(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority ?: return false
        val owner = runCatching { providerOwner(authority) }.getOrNull()
        return owner != null && owner != context.packageName
    }

    private fun providerOwner(authority: String): String? {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveContentProvider(authority, 0)
        }
        return info?.packageName
    }

    private companion object {
        const val TAG = "IncomingMail"
    }
}
