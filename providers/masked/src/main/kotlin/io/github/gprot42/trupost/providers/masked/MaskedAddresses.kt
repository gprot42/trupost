package io.github.gprot42.trupost.providers.masked

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.Redactor
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MaskedDao
import io.github.gprot42.trupost.core.database.entity.MaskedAddressEntity
import io.github.gprot42.trupost.core.database.entity.MaskedServiceEntity
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.SyncCompanion
import io.github.gprot42.trupost.providers.jmap.JmapClient
import io.github.gprot42.trupost.providers.jmap.JmapConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class MaskedKind { FASTMAIL, SIMPLELOGIN, ADDY }

/** A masked address with the service it belongs to, as the list and messages show it. */
data class Masked(
    val serviceId: String,
    val serviceLabel: String,
    val remoteId: String,
    val email: String,
    val enabled: Boolean,
    val note: String?,
    val createdAtMillis: Long?,
    val forwarded: Int?,
)

data class MaskedServiceInfo(val id: String, val kind: MaskedKind, val label: String, val lastError: String?)

sealed interface AddMaskedResult {
    data object Added : AddMaskedResult
    data object WrongKey : AddMaskedResult

    /** The Fastmail account's token doesn't include Masked Email. */
    data object NotOffered : AddMaskedResult
    data class Failed(val reason: String) : AddMaskedResult
}

/**
 * Masked addresses from the services you connect: make one for each website or sender, see which one a message
 * came to, and switch it off when it starts getting spam. The addresses are kept in the app's database (covered by
 * "Encrypt mail stored on this phone") so messages can be matched offline; refreshed every few hours with the
 * background sync and whenever the list is opened. Keys live in the TokenStore.
 */
@Singleton
class MaskedAddresses @Inject constructor(
    private val dao: MaskedDao,
    private val tokens: TokenStore,
    private val accountDao: AccountDao,
) : SyncCompanion {
    internal var serviceFor: suspend (MaskedServiceEntity) -> MaskedService = ::open

    val services: Flow<List<MaskedServiceInfo>> =
        dao.observeServices().map { services -> services.map { MaskedServiceInfo(it.id, MaskedKind.valueOf(it.kind), it.label, it.lastError) } }

    val addresses: Flow<List<Masked>> = combine(dao.observeServices(), dao.observeAddresses()) { services, addresses ->
        val labels = services.associate { it.id to it.label }
        addresses.map { it.toModel(labels[it.serviceId].orEmpty()) }
    }

    /** Of [emails] (a message's recipients), the masked addresses among them. */
    fun observeFor(emails: List<String>): Flow<List<Masked>> =
        combine(dao.observeServices(), dao.observeWithEmails(emails.map { it.lowercase() })) { services, addresses ->
            val labels = services.associate { it.id to it.label }
            addresses.map { it.toModel(labels[it.serviceId].orEmpty()) }
        }

    /** Connects SimpleLogin or addy.io with an API key; [baseUrl] for a server of your own. */
    suspend fun addWithKey(kind: MaskedKind, key: String, baseUrl: String?): AddMaskedResult = withContext(Dispatchers.IO) {
        val server = baseUrl?.trim()?.ifEmpty { null }
        val service = MaskedServiceEntity(UUID.randomUUID().toString(), kind.name, labelFor(kind, server), server)
        tokens.put(slot(service.id), key.trim())
        val result = firstRefresh(service)
        if (result != AddMaskedResult.Added) tokens.remove(slot(service.id))
        result
    }

    /** Fastmail's Masked Email through a Fastmail account already on the phone. */
    suspend fun addFastmail(accountId: String): AddMaskedResult = withContext(Dispatchers.IO) {
        val id = UUID.randomUUID().toString()
        val service = MaskedServiceEntity(id, MaskedKind.FASTMAIL.name, "Fastmail", accountId = accountId)
        val fastmail = try {
            open(service) as FastmailMasked
        } catch (e: IOException) {
            return@withContext AddMaskedResult.Failed(detail(e))
        }
        val offered = try {
            fastmail.available()
        } catch (e: IOException) {
            return@withContext AddMaskedResult.Failed(detail(e))
        }
        if (!offered) AddMaskedResult.NotOffered else firstRefresh(service)
    }

    private suspend fun firstRefresh(service: MaskedServiceEntity): AddMaskedResult = try {
        val found = serviceFor(service).list()
        dao.insertService(service.copy(lastRefreshAtMillis = System.currentTimeMillis()))
        dao.replaceService(service.id, found.map { it.toEntity(service.id) })
        AddMaskedResult.Added
    } catch (e: MaskedAuthException) {
        MailLog.i(TAG, "masked-address service refused the key: ${e.message}")
        AddMaskedResult.WrongKey
    } catch (e: IOException) {
        MailLog.w(TAG, "couldn't reach the masked-address service", e)
        AddMaskedResult.Failed(detail(e))
    }

    /** A new key for a service that refused the old one, or came back from a backup without one. */
    suspend fun setKey(serviceId: String, key: String) {
        tokens.put(slot(serviceId), key.trim())
        dao.refreshed(serviceId, 0, null)
        refresh(force = true)
    }

    suspend fun remove(serviceId: String) {
        dao.deleteService(serviceId)
        tokens.remove(slot(serviceId))
    }

    /** A new address for [note] (what it is for) and, optionally, the [website] it is for. */
    suspend fun create(serviceId: String, note: String, website: String?): Masked = withContext(Dispatchers.IO) {
        val service = dao.service(serviceId) ?: throw IOException("service removed")
        val made = serviceFor(service).create(note.trim(), website?.trim()?.ifEmpty { null })
        val entity = made.toEntity(serviceId).let { if (it.note == null) it.copy(note = note.trim().ifEmpty { null }) else it }
        dao.upsertAddresses(listOf(entity))
        entity.toModel(service.label)
    }

    /** Switches an address on or off at its service; mail to an address that is off no longer reaches you. */
    suspend fun setEnabled(address: Masked, enabled: Boolean) = withContext(Dispatchers.IO) {
        val service = dao.service(address.serviceId) ?: throw IOException("service removed")
        serviceFor(service).setEnabled(address.remoteId, enabled)
        dao.setEnabled(address.serviceId, address.remoteId, enabled)
    }

    suspend fun delete(address: Masked) = withContext(Dispatchers.IO) {
        val service = dao.service(address.serviceId) ?: throw IOException("service removed")
        serviceFor(service).delete(address.remoteId)
        dao.deleteAddress(address.serviceId, address.remoteId)
    }

    /** With the background sync: every service not refreshed for a while. */
    override suspend fun run() = refresh(force = false)

    suspend fun refresh(force: Boolean = true) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        for (service in dao.services().filter { force || (it.lastRefreshAtMillis ?: 0) + EVERY_MS < now }) {
            val error = try {
                dao.replaceService(service.id, serviceFor(service).list().map { it.toEntity(service.id) })
                null
            } catch (e: MaskedAuthException) {
                MailLog.w(TAG, "masked-address service refused the key", e)
                WRONG_KEY
            } catch (e: IOException) {
                MailLog.w(TAG, "masked-address refresh failed", e)
                detail(e)
            }
            dao.refreshed(service.id, now, error)
        }
    }

    /** The JMAP accounts that could offer Fastmail's Masked Email. */
    suspend fun fastmailAccounts(): List<Pair<String, String>> = accountDao.getAll()
        .filter { it.provider == Provider.JMAP && it.serverConfig?.let { c -> JmapConfig.isFastmail(JmapConfig.fromJson(c).sessionUrl) } == true }
        .map { it.id to it.email }

    private suspend fun open(service: MaskedServiceEntity): MaskedService = when (MaskedKind.valueOf(service.kind)) {
        MaskedKind.SIMPLELOGIN -> SimpleLogin(key(service), service.baseUrl)
        MaskedKind.ADDY -> Addy(key(service), service.baseUrl)
        MaskedKind.FASTMAIL -> {
            val accountId = service.accountId ?: throw IOException("no account")
            val config = accountDao.get(accountId)?.serverConfig?.let(JmapConfig::fromJson) ?: throw IOException("account removed")
            FastmailMasked(JmapClient(config, tokens.get(accountId) ?: throw MaskedAuthException("signed out")))
        }
    }

    private suspend fun key(service: MaskedServiceEntity) = tokens.get(slot(service.id)) ?: throw MaskedAuthException("no key stored")

    companion object {
        private const val TAG = "Masked"
        private const val EVERY_MS = 6 * 60 * 60 * 1000L
        private const val DETAIL_LENGTH = 200

        /** Stored as a service's last error when the key was refused; Settings says so in words. */
        const val WRONG_KEY = "wrong-key"

        private fun slot(id: String) = "masked:$id"

        private fun detail(e: Exception) = Redactor.redact(e.message.orEmpty()).take(DETAIL_LENGTH)

        private fun labelFor(kind: MaskedKind, baseUrl: String?): String {
            val name = if (kind == MaskedKind.ADDY) "addy.io" else "SimpleLogin"
            val host = baseUrl?.trim()?.ifEmpty { null }?.substringAfter("://")?.substringBefore('/')
            return if (host == null) name else "$name ($host)"
        }

        private fun MaskedAddress.toEntity(serviceId: String) =
            MaskedAddressEntity(serviceId, remoteId, email.lowercase(), enabled, note, createdAtMillis, forwarded)

        private fun MaskedAddressEntity.toModel(label: String) =
            Masked(serviceId, label, remoteId, email, enabled, note, createdAtMillis, forwarded)
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class MaskedModule {
    @Binds
    @IntoSet
    abstract fun companion(masked: MaskedAddresses): SyncCompanion
}
