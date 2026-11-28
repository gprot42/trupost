package io.github.gprot42.trupost.core.database

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Optional encryption of the mail database (messages, bodies, drafts, search index) with SQLCipher, AES-256.
 *
 * The database key is 32 random bytes, kept in a file encrypted by a key in the Android Keystore, which never
 * leaves the phone's secure hardware. A copy of the database files alone is unreadable; reading it needs this
 * app running on this phone. Whether the database is encrypted is read from the file itself, so what Settings
 * shows is always the truth.
 *
 * Switching is done on a closed database: [convert] writes a complete new copy beside the old one and only then
 * puts it in place, so a failure part-way leaves the old database as it was.
 */
object StorageEncryption {
    const val DATABASE_NAME = "mail.db"
    private const val KEY_FILE = "mail-db.key"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val WRAP_ALIAS = "trupost_mail_db_wrap"
    private const val KEY_BYTES = 32
    private const val GCM_TAG_BITS = 128
    private const val GCM_IV_BYTES = 12
    private val PLAIN_HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

    @Volatile private var loaded = false

    private fun loadLibrary() {
        if (!loaded) {
            System.loadLibrary("sqlcipher")
            loaded = true
        }
    }

    /** True when the database file exists and isn't a plain SQLite file. */
    fun isEncrypted(context: Context): Boolean {
        val file = context.getDatabasePath(DATABASE_NAME)
        if (!file.exists() || file.length() < PLAIN_HEADER.size) return false
        val head = file.inputStream().use { it.readNBytesCompat(PLAIN_HEADER.size) }
        return !head.contentEquals(PLAIN_HEADER)
    }

    /** What Room needs to open the database: SQLCipher with the key when it is encrypted, the platform otherwise. */
    fun openHelperFactory(context: Context): SupportOpenHelperFactory? {
        if (!isEncrypted(context)) return null
        loadLibrary()
        return SupportOpenHelperFactory(sqlKey(readKey(context)).toByteArray(Charsets.US_ASCII))
    }

    /** Closes [database] (for good: the app must start again to use the database) and converts it. */
    fun closeAndConvert(context: Context, database: MailDatabase, encrypt: Boolean) {
        database.close()
        convert(context, encrypt)
    }

    /**
     * Turns encryption on or off for the database at rest. The database must be closed (Room closed, nothing
     * using it). Does nothing when it is already in the state asked for.
     */
    fun convert(context: Context, encrypt: Boolean) {
        if (isEncrypted(context) == encrypt) return
        loadLibrary()
        val db = context.getDatabasePath(DATABASE_NAME)
        val next = File(db.parentFile, "$DATABASE_NAME.converting").also(::deleteDatabaseFiles)
        val key = if (encrypt) newKey(context) else readKey(context)
        val (fromKey, toKey) = if (encrypt) "" to sqlKey(key) else sqlKey(key) to ""
        // Allowed to create files: the copy is made as an attached database, which inherits these flags.
        val flags = SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY
        val source = SQLiteDatabase.openDatabase(db.path, fromKey, null, flags, null, null)
        try {
            // Everything in the write-ahead log goes into the main file first, so the export sees all of it.
            source.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", emptyArray()).use { it.moveToFirst() }
            val version = source.version
            source.execSQL("ATTACH DATABASE ? AS converted KEY ?", arrayOf<Any>(next.path, toKey))
            source.rawQuery("SELECT sqlcipher_export('converted')", emptyArray()).use { it.moveToFirst() }
            // Room's schema version isn't part of the export.
            source.execSQL("PRAGMA converted.user_version = $version")
            source.execSQL("DETACH DATABASE converted")
        } finally {
            source.close()
        }
        // The full-text index refers to message rows by number; rebuilding it makes sure it matches the copy.
        SQLiteDatabase.openDatabase(next.path, toKey, null, SQLiteDatabase.OPEN_READWRITE, null, null).use {
            it.execSQL("INSERT INTO messages_fts(messages_fts) VALUES('rebuild')")
        }
        deleteDatabaseFiles(db, keepMain = true)
        check(next.renameTo(db)) { "couldn't put the converted database in place" }
        if (!encrypt) forgetKey(context)
    }

    private fun deleteDatabaseFiles(file: File, keepMain: Boolean = false) {
        if (!keepMain) file.delete()
        listOf("-wal", "-shm", "-journal").forEach { File(file.path + it).delete() }
    }

    /** SQLCipher's raw-key form: the key is used as it is, without deriving one from a passphrase. */
    private fun sqlKey(key: ByteArray) = "x'" + key.joinToString("") { "%02x".format(it) } + "'"

    // ---- the key, wrapped by the Keystore ----

    private fun keyFile(context: Context) = File(context.noBackupFilesDir, KEY_FILE)

    private fun newKey(context: Context): ByteArray {
        val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, wrappingKey()) }
        keyFile(context).writeBytes(cipher.iv + cipher.doFinal(key))
        return key
    }

    private fun readKey(context: Context): ByteArray {
        val stored = keyFile(context).readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(GCM_TAG_BITS, stored, 0, GCM_IV_BYTES))
        return cipher.doFinal(stored, GCM_IV_BYTES, stored.size - GCM_IV_BYTES)
    }

    private fun forgetKey(context: Context) {
        keyFile(context).delete()
        runCatching { KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(WRAP_ALIAS) }
    }

    /** Not tied to unlocking the phone: background sync has to open the database while the screen is off. */
    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getKey(WRAP_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(WRAP_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val out = ByteArray(n)
        var read = 0
        while (read < n) {
            val got = read(out, read, n - read)
            if (got < 0) break
            read += got
        }
        return out.copyOf(read)
    }
}
