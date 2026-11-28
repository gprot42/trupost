package io.github.gprot42.trupost.providers.masked

import io.github.gprot42.trupost.providers.jmap.JmapClient
import io.github.gprot42.trupost.providers.masked.MaskedHttp.obj
import io.github.gprot42.trupost.providers.masked.MaskedHttp.string
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.time.Instant

/**
 * Fastmail's Masked Email, through the account's own JMAP connection. The account's API token needs the Masked
 * Email permission. Turning an address off sends its mail to Trash at Fastmail; deleting makes it bounce.
 */
class FastmailMasked(private val client: JmapClient) : MaskedService {
    /** True if this account's session offers Masked Email (and its token may use it). */
    suspend fun available(): Boolean = CAPABILITY in client.session().capabilities

    override fun list(): List<MaskedAddress> = runBlocking {
        val answer = call("MaskedEmail/get" to buildJsonObject { put("ids", JsonNull) })
        (answer["list"] as? JsonArray).orEmpty().mapNotNull { it.obj()?.let(::address) }
            .filter { it.second != "deleted" }.map { it.first }
    }

    override fun create(note: String, website: String?): MaskedAddress = runBlocking {
        val args = buildJsonObject {
            putJsonObject("create") {
                putJsonObject("new") {
                    // Created enabled: a "pending" one is deleted by Fastmail after a day unless mail arrives.
                    put("state", "enabled")
                    put("description", note)
                    originOf(website)?.let { put("forDomain", it) }
                }
            }
        }
        val answer = call("MaskedEmail/set" to args)
        val created = answer["created"]?.obj()?.get("new")?.obj() ?: throw IOException(notDone(answer, "notCreated"))
        val email = created.string("email") ?: throw IOException("Fastmail gave no address")
        MaskedAddress(created.string("id") ?: email, email.lowercase(), true, note.ifBlank { null }, System.currentTimeMillis())
    }

    override fun setEnabled(remoteId: String, enabled: Boolean) = setState(remoteId, if (enabled) "enabled" else "disabled")

    override fun delete(remoteId: String) = setState(remoteId, "deleted")

    private fun setState(remoteId: String, state: String) = runBlocking {
        val update = buildJsonObject { putJsonObject("update") { putJsonObject(remoteId) { put("state", state) } } }
        val answer = call("MaskedEmail/set" to update)
        if (answer["updated"]?.obj()?.containsKey(remoteId) != true) throw IOException(notDone(answer, "notUpdated"))
    }

    private suspend fun call(request: Pair<String, JsonObject>): JsonObject = client.call(request, extra = listOf(CAPABILITY)).getValue("c0")

    private fun notDone(answer: JsonObject, key: String): String =
        answer[key]?.obj()?.values?.firstOrNull()?.obj()?.let { it.string("description") ?: it.string("type") } ?: "Fastmail refused"

    private fun address(o: JsonObject): Pair<MaskedAddress, String>? {
        val email = o.string("email") ?: return null
        val note = o.string("description")?.ifBlank { null } ?: o.string("forDomain")?.substringAfter("://")
        return MaskedAddress(
            remoteId = o.string("id") ?: return null,
            email = email.lowercase(),
            enabled = o.string("state") != "disabled",
            note = note,
            createdAtMillis = o.string("createdAt")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
        ) to o.string("state").orEmpty()
    }

    companion object {
        const val CAPABILITY = "https://www.fastmail.com/dev/maskedemail"

        /** Fastmail wants the website as an origin: "https://shop.example", no path. */
        fun originOf(website: String?): String? = SimpleLogin.hostOf(website)?.let { "https://$it" }
    }
}
