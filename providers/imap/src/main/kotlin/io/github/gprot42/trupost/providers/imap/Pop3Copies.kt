package io.github.gprot42.trupost.providers.imap

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.security.FileCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whole POP3 messages kept on the phone, so they can be deleted from the server and still be read (with their
 * attachments) here. Always stored encrypted with the phone's key ([FileCipher]): this is mail, kept for good.
 */
@Singleton
class Pop3Copies @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cipher: FileCipher,
) {
    private fun dir(accountId: String) = File(context.filesDir, "pop3/${hash(accountId)}")

    private fun file(accountId: String, uid: String) = cipher.encryptedFile(dir(accountId), "${hash(uid)}.eml")

    suspend fun save(accountId: String, uid: String, raw: ByteArray) = withContext(Dispatchers.IO) {
        dir(accountId).mkdirs()
        cipher.write(file(accountId, uid)) { it.write(raw) }
    }

    suspend fun read(accountId: String, uid: String): ByteArray? = withContext(Dispatchers.IO) {
        file(accountId, uid).takeIf { it.exists() }?.let { f -> cipher.read(f).use { it.readBytes() } }
    }

    fun has(accountId: String, uid: String): Boolean = file(accountId, uid).exists()

    /** Copies of messages no longer on the phone (deleted for good here) go too. */
    suspend fun keepOnly(accountId: String, uids: Set<String>) = withContext(Dispatchers.IO) {
        val wanted = uids.map { file(accountId, it).name }.toSet()
        dir(accountId).listFiles().orEmpty().filter { it.name !in wanted }.forEach { it.delete() }
    }

    suspend fun removeAccount(accountId: String) = withContext(Dispatchers.IO) { dir(accountId).deleteRecursively() }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(HASH_BYTES).joinToString("") { "%02x".format(it) }

    private companion object {
        const val HASH_BYTES = 16
    }
}
