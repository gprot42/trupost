package io.github.gprot42.trupost.core.data

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.crypto.PgpException
import io.github.gprot42.trupost.core.crypto.PgpPassphrase
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.AddressBookDao
import io.github.gprot42.trupost.core.database.dao.MaskedDao
import io.github.gprot42.trupost.core.database.entity.MaskedServiceEntity
import io.github.gprot42.trupost.core.database.entity.AddressBookEntity
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.database.dao.RulesDao
import io.github.gprot42.trupost.core.database.dao.SortRuleDao
import io.github.gprot42.trupost.core.database.entity.SenderEntity
import io.github.gprot42.trupost.core.database.entity.SortRuleEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64
import javax.inject.Inject

/**
 * A backup of how the app is set up, in one passphrase-encrypted file: settings, sorting rules, the senders you
 * made decisions about, each account's name, signature and send-as addresses, and the public keys and
 * certificates collected from other people. Optionally your own encryption keys too.
 *
 * Also which accounts use a security key (the key's serial and public certificate), and the address books
 * (server, user name and name), and the masked-address services you connected. Never in it: passwords and sign-in
 * tokens, and mail. Secrets that are yours to give - your encryption keys and masked-address service keys - only when
 * you choose to include them. After restoring you sign in to each account again, and
 * what belongs to an account is put back once that account is on the phone; restore again after adding more.
 *
 * The file is an OpenPGP message encrypted with the passphrase (`gpg --decrypt` opens it), holding JSON.
 */
// One source per part of the setup it carries; grouping them would only hide what goes into the file.
@Suppress("LongParameterList")
class SetupBackup @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val accountDao: AccountDao,
    private val rulesDao: RulesDao,
    private val sortRuleDao: SortRuleDao,
    private val pgp: PgpRepository,
    private val smime: SmimeRepository,
    private val addressBooks: AddressBookDao,
    private val tokens: TokenStore,
    private val masked: MaskedDao,
) {
    /** What a restore did: accounts whose details came back, and those in the backup that aren't on this phone. */
    data class Restored(val accounts: List<String>, val missingAccounts: List<String>, val keys: Int)

    sealed class Failure(message: String) : Exception(message) {
        class WrongPassphrase : Failure("wrong passphrase")
        class NotABackup : Failure("not a Trupost backup")
    }

    suspend fun write(target: Uri, passphrase: CharArray, includeOwnKeys: Boolean) = withContext(Dispatchers.IO) {
        val json = build(includeOwnKeys).toString().toByteArray(Charsets.UTF_8)
        val armored = PgpPassphrase.encrypt(json, passphrase)
        val out = context.contentResolver.openOutputStream(target, "w") ?: throw IOException("can't write there")
        out.use { it.write(armored.toByteArray(Charsets.US_ASCII)) }
    }

    suspend fun restore(source: Uri, passphrase: CharArray): Restored = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(source) ?: throw IOException("can't read it")
        val data = input.use { it.readBytes() }
        val plain = try {
            PgpPassphrase.decrypt(data, passphrase)
        } catch (ignored: PgpException.WrongPassphrase) {
            throw Failure.WrongPassphrase()
        } catch (ignored: PgpException) {
            throw Failure.NotABackup()
        }
        val json = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull()
            ?.takeIf { it.optString("format") == FORMAT } ?: throw Failure.NotABackup()
        apply(json)
    }

    // ---- writing ----

    private suspend fun build(includeOwnKeys: Boolean): JSONObject {
        val root = JSONObject().put("format", FORMAT).put("version", VERSION).put("createdAt", System.currentTimeMillis())
        root.put("settings", JSONObject().apply { settings.exportRaw().forEach { (k, v) -> put(k, typed(v)) } })
        root.put(
            "accounts",
            JSONArray(
                accountDao.getAll().map { a ->
                    JSONObject().put("id", a.id).put("email", a.email).put("displayName", a.displayName ?: JSONObject.NULL)
                        .put("signature", a.signature).put("aliases", a.aliases)
                },
            ),
        )
        root.put("senders", JSONArray(rulesDao.chosenSenders().map(::senderJson)))
        root.put("sortRules", JSONArray(sortRuleDao.all().map(::ruleJson)))
        root.put("publicKeys", JSONArray(pgp.exportKnown().map { (armored, auto) -> JSONObject().put("armored", armored).put("automatic", auto) }))
        root.put("certificates", JSONArray(smime.exportCertificates().map { Base64.getEncoder().encodeToString(it) }))
        root.put("securityKeys", JSONObject(pgp.exportSecurityKeys()))
        root.put(
            "addressBooks",
            JSONArray(
                addressBooks.all().map { b ->
                    JSONObject().put("url", b.url).put("username", b.username).put("name", b.displayName ?: JSONObject.NULL)
                        .put("accountId", b.accountId ?: JSONObject.NULL)
                },
            ),
        )
        root.put("maskedServices", JSONArray(masked.services().map { m -> maskedJson(m, includeOwnKeys) }))
        if (includeOwnKeys) {
            root.put(
                "ownKeys",
                JSONObject()
                    .put("pgp", JSONObject(pgp.exportOwnSecrets()))
                    .put("smime", JSONObject(smime.exportOwnIdentities())),
            )
        }
        return root
    }

    /** A masked-address service; its key only with [withKey] (the "include my own keys" choice). */
    private suspend fun maskedJson(m: MaskedServiceEntity, withKey: Boolean) = JSONObject()
        .put("id", m.id).put("kind", m.kind).put("label", m.label)
        .put("baseUrl", m.baseUrl ?: JSONObject.NULL).put("accountId", m.accountId ?: JSONObject.NULL)
        .put("key", (if (withKey) tokens.get(maskedSlot(m.id)) else null) ?: JSONObject.NULL)

    /** A setting with its type, so it comes back as the same type. */
    private fun typed(value: Any): JSONObject = when (value) {
        is Boolean -> JSONObject().put("b", value)
        is Int -> JSONObject().put("i", value)
        is Long -> JSONObject().put("l", value)
        is Float -> JSONObject().put("f", value.toDouble())
        is Set<*> -> JSONObject().put("ss", JSONArray(value.map { it.toString() }))
        else -> JSONObject().put("s", value.toString())
    }

    private fun senderJson(s: SenderEntity) = JSONObject().put("address", s.address).put("decision", s.decision ?: JSONObject.NULL)
        .put("vip", s.vip).put("unsubscribedAtMillis", s.unsubscribedAtMillis ?: JSONObject.NULL)

    private fun ruleJson(r: SortRuleEntity) = JSONObject().put("id", r.id).put("accountId", r.accountId ?: JSONObject.NULL)
        .put("fromContains", r.fromContains).put("subjectContains", r.subjectContains).put("toContains", r.toContains)
        .put("action", r.action).put("target", r.target ?: JSONObject.NULL).put("targetName", r.targetName ?: JSONObject.NULL)
        .put("enabled", r.enabled).put("position", r.position).put("createdAtMillis", r.createdAtMillis)

    // ---- restoring ----

    private suspend fun apply(json: JSONObject): Restored {
        json.optJSONObject("settings")?.let { restoreSettings(it) }
        val here = accountDao.getAll().associateBy { it.id }.keys
        val (restored, missing) = restoreAccounts(json.optJSONArray("accounts").objects(), here)
        restoreSenders(json.optJSONArray("senders").objects())
        restoreRules(json.optJSONArray("sortRules").objects(), here)
        pgp.restoreKnown(json.optJSONArray("publicKeys").objects().map { it.getString("armored") to it.optBoolean("automatic") })
        smime.restoreCertificates(json.optJSONArray("certificates").strings().mapNotNull { runCatching { Base64.getDecoder().decode(it) }.getOrNull() })
        val keys = json.optJSONObject("ownKeys")?.let { restoreOwnKeys(it, here) } ?: 0
        json.optJSONObject("securityKeys")?.let { k -> k.keys().asSequence().filter { it in here }.forEach { pgp.restoreSecurityKey(it, k.getString(it)) } }
        restoreAddressBooks(json.optJSONArray("addressBooks").objects(), here)
        restoreMasked(json.optJSONArray("maskedServices").objects(), here)
        return Restored(restored, missing, keys)
    }

    private suspend fun restoreSettings(s: JSONObject) {
        settings.importRaw(s.keys().asSequence().mapNotNull { k -> untyped(s.optJSONObject(k))?.let { k to it } }.toMap())
    }

    /** Puts back each account's details; returns the addresses restored and those not on this phone. */
    private suspend fun restoreAccounts(accounts: List<JSONObject>, here: Set<String>): Pair<List<String>, List<String>> {
        val (present, absent) = accounts.partition { it.getString("id") in here }
        for (a in present) {
            val id = a.getString("id")
            a.optStringOrNull("displayName")?.let { accountDao.setDisplayName(id, it) }
            accountDao.setSignature(id, a.optString("signature"))
            accountDao.setAliases(id, a.optString("aliases"))
        }
        return present.map { it.optString("email") } to absent.map { it.optString("email") }
    }

    private suspend fun restoreSenders(senders: List<JSONObject>) {
        for (s in senders) {
            val address = s.getString("address").lowercase()
            val current = rulesDao.sender(address) ?: SenderEntity(address)
            rulesDao.upsertSender(
                current.copy(
                    decision = s.optStringOrNull("decision") ?: current.decision,
                    automatic = false,
                    vip = s.optBoolean("vip") || current.vip,
                    unsubscribedAtMillis = s.optLongOrNull("unsubscribedAtMillis") ?: current.unsubscribedAtMillis,
                ),
            )
        }
    }

    /** A rule for an account that isn't here would move nothing; it comes back when restoring after adding it. */
    private suspend fun restoreRules(rules: List<JSONObject>, here: Set<String>) {
        rules.filter { r -> r.optStringOrNull("accountId")?.let { it in here } ?: true }.forEach { r ->
            sortRuleDao.upsert(
                SortRuleEntity(
                    id = r.getString("id"), accountId = r.optStringOrNull("accountId"),
                    fromContains = r.optString("fromContains"), subjectContains = r.optString("subjectContains"),
                    toContains = r.optString("toContains"), action = r.getString("action"),
                    target = r.optStringOrNull("target"), targetName = r.optStringOrNull("targetName"),
                    enabled = r.optBoolean("enabled", true), position = r.optInt("position"),
                    createdAtMillis = r.optLong("createdAtMillis", System.currentTimeMillis()),
                ),
            )
        }
    }

    /** Own keys for the accounts on this phone; returns how many came back. */
    private suspend fun restoreOwnKeys(own: JSONObject, here: Set<String>): Int {
        var count = 0
        own.optJSONObject("pgp")?.let { k ->
            k.keys().asSequence().filter { it in here }.forEach { id ->
                if (runCatching { pgp.restoreOwnSecret(id, k.getString(id)) }.isSuccess) count++
            }
        }
        own.optJSONObject("smime")?.let { k ->
            k.keys().asSequence().filter { it in here }.forEach { id ->
                smime.restoreOwnIdentity(id, k.getString(id))
                count++
            }
        }
        return count
    }

    /**
     * Address books come back without passwords. One added from a mail account that is signed in here again uses
     * that account's password; the others ask for theirs in Settings.
     */
    private suspend fun restoreAddressBooks(books: List<JSONObject>, here: Set<String>) {
        val known = addressBooks.all().map { it.url }.toSet()
        for (b in books.filter { it.getString("url") !in known }) {
            val id = java.util.UUID.randomUUID().toString()
            val account = b.optStringOrNull("accountId")?.takeIf { it in here }
            val password = account?.let { tokens.get(it) }
            if (password != null) tokens.put("carddav:$id", password)
            addressBooks.insert(
                AddressBookEntity(
                    id, b.getString("url"), b.getString("username"), b.optStringOrNull("name"), account,
                    lastSyncAtMillis = null, lastError = if (password == null) NEEDS_PASSWORD else null,
                ),
            )
        }
    }

    /**
     * Masked-address services come back with their keys if the backup has them. Without, SimpleLogin and addy.io ask
     * for theirs on the Masked addresses page; Fastmail needs none of its own (it uses the account's sign-in), so it
     * comes back once that account is on the phone. The addresses themselves are fetched again from the service.
     */
    private suspend fun restoreMasked(services: List<JSONObject>, here: Set<String>) {
        val known = masked.services().map { it.id }.toSet()
        for (m in services.filter { it.getString("id") !in known }) {
            val id = m.getString("id")
            val account = m.optStringOrNull("accountId")
            if (account != null && account !in here) continue
            val key = m.optStringOrNull("key")
            if (key != null) tokens.put(maskedSlot(id), key)
            val needsKey = account == null && key == null
            masked.insertService(
                MaskedServiceEntity(
                    id, m.getString("kind"), m.getString("label"), m.optStringOrNull("baseUrl"), account,
                    lastRefreshAtMillis = null, lastError = if (needsKey) NEEDS_KEY else null,
                ),
            )
        }
    }

    private fun maskedSlot(id: String) = "masked:$id"

    private fun untyped(o: JSONObject?): Any? = when {
        o == null -> null
        o.has("b") -> o.getBoolean("b")
        o.has("i") -> o.getInt("i")
        o.has("l") -> o.getLong("l")
        o.has("f") -> o.getDouble("f").toFloat()
        o.has("ss") -> o.getJSONArray("ss").strings().toSet()
        o.has("s") -> o.getString("s")
        else -> null
    }

    private fun JSONArray?.objects(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

    private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).mapNotNull { a.optString(it) } }.orEmpty()

    private fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name) || !has(name)) null else optString(name)

    private fun JSONObject.optLongOrNull(name: String): Long? = if (isNull(name) || !has(name)) null else optLong(name)

    private companion object {
        const val FORMAT = "trupost-backup"
        const val VERSION = 1

        /** Matches AddressBooks.WRONG_PASSWORD: Settings asks for the password. */
        const val NEEDS_PASSWORD = "wrong-password"

        /** Matches MaskedAddresses.WRONG_KEY: the Masked addresses page asks for the key. */
        const val NEEDS_KEY = "wrong-key"
    }
}
