package io.github.gprot42.trupost.core.security

import android.content.Context
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.StreamingAead
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.streamingaead.StreamingAeadConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.SeekableByteChannel
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts files the app keeps on the phone (downloaded attachments): AES-256-GCM in 4 KB segments (Tink's
 * streaming AEAD), with the key wrapped by a key in the Android Keystore, so the files are useless copied off the
 * phone. Segments mean a file can be read from any point, which viewers of long PDFs and videos need, without
 * ever writing the plain file out.
 */
@Singleton
class FileCipher @Inject constructor(@ApplicationContext private val context: Context) {
    private val streaming: StreamingAead by lazy {
        StreamingAeadConfig.register()
        AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM_HKDF_4KB"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(StreamingAead::class.java)
    }

    /** True for a file this class wrote (judged by its name). */
    fun isEncrypted(file: File): Boolean = file.name.endsWith(SUFFIX)

    /** Where the encrypted form of [plainName] goes in [dir]. */
    fun encryptedFile(dir: File, plainName: String): File = File(dir, plainName + SUFFIX)

    /** The name of the file as it was before encryption. */
    fun plainName(file: File): String = file.name.removeSuffix(SUFFIX)

    /** Writes [file] encrypted; [write] gets a stream that encrypts as it goes. */
    fun write(file: File, write: (OutputStream) -> Unit) {
        FileOutputStream(file).use { out -> streaming.newEncryptingStream(out, ASSOCIATED).use(write) }
    }

    /** Reads a file this class wrote, from the start. Throws if it was altered. */
    fun read(file: File): InputStream = streaming.newDecryptingStream(FileInputStream(file), ASSOCIATED)

    /** Reads a file this class wrote from any position: for viewers that jump around in a file. */
    fun seekable(file: File): SeekableByteChannel =
        streaming.newSeekableDecryptingChannel(FileInputStream(file).channel, ASSOCIATED)

    private companion object {
        const val SUFFIX = ".tpenc"
        const val KEYSET_NAME = "attachment_keyset"
        const val KEYSET_PREFS = "attachment_keyset_prefs"
        const val MASTER_KEY_URI = "android-keystore://attachment_master_key"

        /** Bound into every file, so files from elsewhere can't be passed off as ours. */
        val ASSOCIATED = "trupost-attachment-v1".toByteArray()
    }
}
