package io.github.gprot42.trupost.core.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.security.FileCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Attachment files on the phone, kept encrypted when "Encrypt downloaded attachments" is on (see [FileCipher]).
 * Everything that reads or hands out an attachment file goes through here, so it needn't know which form a file
 * is in. Another app opening an encrypted file reads it through [VaultProvider], which decrypts as it reads: the
 * plain file is never written out.
 */
@Singleton
class AttachmentStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cipher: FileCipher,
    private val settings: SettingsRepository,
    private val messageDao: MessageDao,
) {
    /** Where downloaded attachments live; [VaultProvider] serves nothing outside it. */
    val root: File get() = File(context.cacheDir, ROOT)

    /** Saves [bytes] as [name] in [dir], encrypted if the setting is on. Returns the file as stored. */
    suspend fun save(dir: File, name: String, bytes: ByteArray): File = withContext(Dispatchers.IO) {
        dir.mkdirs()
        if (settings.current().encryptAttachments) {
            cipher.encryptedFile(dir, name).also { file -> cipher.write(file) { it.write(bytes) } }
        } else {
            File(dir, name).also { it.writeBytes(bytes) }
        }
    }

    fun input(file: File): InputStream = if (cipher.isEncrypted(file)) cipher.read(file) else file.inputStream()

    suspend fun bytes(file: File): ByteArray = withContext(Dispatchers.IO) { input(file).use { it.readBytes() } }

    /** The file's own name, without the marker an encrypted file carries. */
    fun name(file: File): String = if (cipher.isEncrypted(file)) cipher.plainName(file) else file.name

    /** A read-only descriptor that can seek, as PdfRenderer and viewers need. Encrypted files decrypt as read. */
    fun descriptor(file: File): ParcelFileDescriptor =
        if (cipher.isEncrypted(file)) decrypting(context, cipher, file) else ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)

    /** The address another app opens the file by: Android's file provider, or [VaultProvider] for encrypted files. */
    fun uriFor(file: File): Uri =
        if (cipher.isEncrypted(file)) {
            VaultProvider.uriFor(context, file.relativeTo(root).path)
        } else {
            FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        }

    /**
     * Rewrites every attachment already on the phone in the form [encrypt] asks for, after the setting changes.
     * Files of opened encrypted mail are dropped instead: they are made again when next opened.
     */
    suspend fun convertAll(encrypt: Boolean): Int = withContext(Dispatchers.IO) {
        val converted = messageDao.downloadedFilesBefore(Long.MAX_VALUE).count { convert(it.id, File(it.path), encrypt) }
        clearOpened()
        // Plain copies left behind (of mail since deleted, or that failed to convert) shouldn't outlive the switch.
        if (encrypt) root.walkTopDown().filter { it.isFile && !cipher.isEncrypted(it) }.forEach { it.delete() }
        converted
    }

    /**
     * Deletes files taken out of encrypted mail to be opened, so they don't stay readable on the phone. They are
     * made again when next opened. Ones made after [before] are kept: an app may still be showing them.
     */
    suspend fun clearOpened(before: Long = Long.MAX_VALUE) = withContext(Dispatchers.IO) {
        root.listFiles { f -> f.name.startsWith(OPENED_PREFIX) }.orEmpty()
            .filter { dir -> (dir.walkTopDown().maxOfOrNull { it.lastModified() } ?: 0) < before }
            .forEach { it.deleteRecursively() }
    }

    /** One file into the other form; true if it was converted. A file that can't be is dropped, to download again. */
    private suspend fun convert(id: String, file: File, encrypt: Boolean): Boolean {
        if (!file.exists() || cipher.isEncrypted(file) == encrypt) return false
        return try {
            val target = if (encrypt) encryptCopy(file) else decryptCopy(file)
            messageDao.setAttachmentPath(id, target.absolutePath)
            file.delete()
            true
        } catch (e: IOException) {
            forget(id, file, e)
        } catch (e: GeneralSecurityException) {
            forget(id, file, e)
        }
    }

    private fun encryptCopy(file: File): File = cipher.encryptedFile(file.parentFile!!, file.name).also { target ->
        file.inputStream().use { source -> cipher.write(target) { source.copyTo(it) } }
    }

    private fun decryptCopy(file: File): File = File(file.parentFile, cipher.plainName(file)).also { target ->
        cipher.read(file).use { source -> target.outputStream().use { source.copyTo(it) } }
    }

    private suspend fun forget(id: String, file: File, cause: Exception): Boolean {
        MailLog.w(TAG, "couldn't convert a stored attachment; it will download again", cause)
        file.delete()
        messageDao.forgetDownloadedFiles(listOf(id))
        return false
    }

    companion object {
        private const val TAG = "AttachmentStore"
        const val ROOT = "attachments"

        /** Folders of files taken out of encrypted mail, made when one is opened. */
        const val OPENED_PREFIX = "opened-"

        private val reader by lazy { HandlerThread("attachment-reader").apply { start() } }

        /** A descriptor over [file] that decrypts each piece as the reader asks for it. */
        internal fun decrypting(context: Context, cipher: FileCipher, file: File): ParcelFileDescriptor {
            val channel = try {
                cipher.seekable(file)
            } catch (e: GeneralSecurityException) {
                throw IOException("can't read ${file.name}", e)
            }
            // Tink learns the size only once something has been read.
            val size = try {
                channel.read(ByteBuffer.allocate(1))
                channel.size().also { channel.position(0) }
            } catch (e: IOException) {
                channel.close()
                throw e
            }
            val callback = object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = size

                override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
                    channel.position(offset)
                    val buffer = ByteBuffer.wrap(data, 0, size)
                    while (buffer.hasRemaining() && channel.read(buffer) > 0) Unit
                    buffer.position()
                } catch (e: IOException) {
                    throw ErrnoException("read", OsConstants.EIO, e)
                }

                override fun onRelease() {
                    runCatching { channel.close() }
                }
            }
            val storage = context.getSystemService(StorageManager::class.java)
            return storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, Handler(reader.looper))
        }
    }
}

/**
 * Serves encrypted attachments to the app that opens them, decrypting as it reads. Not exported: an app can only
 * read a file the person opened, through the one-off permission that comes with the "open with" request.
 */
class VaultProvider : ContentProvider() {
    private val cipher by lazy { FileCipher(requireNotNull(context)) }
    private val root get() = File(requireNotNull(context).cacheDir, AttachmentStore.ROOT)

    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        return AttachmentStore.decrypting(requireNotNull(context), cipher, fileFor(uri))
    }

    /** Only encrypted files inside the attachments folder, however the path is spelled. */
    private fun fileFor(uri: Uri): File {
        val path = uri.path?.removePrefix("/") ?: throw FileNotFoundException("no path")
        val file = File(root, path).canonicalFile
        val inside = file.path.startsWith(root.canonicalFile.path + File.separator)
        if (!inside || !cipher.isEncrypted(file) || !file.exists()) throw FileNotFoundException("not found")
        return file
    }

    override fun getType(uri: Uri): String? {
        val name = uri.lastPathSegment?.let { File(it) }?.let(cipher::plainName) ?: return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
    }

    /** Name and size, which viewers show and some insist on. */
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val file = fileFor(uri)
        val size = runCatching { cipher.seekable(file).use { it.read(ByteBuffer.allocate(1)); it.size() } }.getOrDefault(0L)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf(cipher.plainName(file), size)) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        fun uriFor(context: Context, relativePath: String): Uri =
            Uri.Builder().scheme("content").authority("${context.packageName}.vault").path(relativePath).build()
    }
}
