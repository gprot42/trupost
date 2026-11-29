package io.github.gprot42.trupost.providers.jmap

import io.github.gprot42.trupost.core.sync.OtherFiltersException
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.providers.imap.SieveScript
import io.github.gprot42.trupost.providers.imap.SieveSettings
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Blocked senders as a Sieve filter the JMAP server runs (JMAP Sieve, RFC 9661), on servers that offer it (Stalwart,
 * Cyrus; not Fastmail). The same script as on IMAP servers, kept under the app's own name: blocked senders' mail goes
 * to Trash before anything else runs. A script that was active before keeps running, included in ours, where the
 * server can include scripts; where it can't, the app says so rather than switching that script off.
 */
internal class JmapSieve(private val c: JmapClient) {
    private data class Script(val id: String, val name: String, val blobId: String?, val active: Boolean)

    suspend fun available(): Boolean = JmapClient.SIEVE in c.session().capabilities

    /** Makes the server block exactly [addresses], filing their mail in the mailbox called [trash]. */
    suspend fun setBlocked(addresses: Set<String>, trash: String?) {
        val extensions = c.session().sieveExtensions
        val scripts = scripts()
        val ours = scripts.firstOrNull { it.name == SieveScript.NAME }
        val active = scripts.firstOrNull { it.active }
        val before = ours?.blobId?.let { SieveScript.read(String(c.download(it, "${SieveScript.NAME}.siv", SIEVE_TYPE), Charsets.UTF_8)) }
            ?: SieveSettings()
        val other = active?.takeIf { it.name != SieveScript.NAME }?.name ?: before.include?.takeIf { name -> scripts.any { it.name == name } }
        val next = before.copy(blocked = addresses.sorted(), blockedFolder = trash.takeIf { addresses.isNotEmpty() }, include = other)

        if (next.isEmpty) {
            // Nothing to block: run what ran before ours again, or nothing.
            if (ours != null && ours.active) {
                val back = scripts.firstOrNull { it.name == other }?.id
                set(if (back != null) mapOf("onSuccessActivateScript" to back) else mapOf("onSuccessDeactivateScript" to true))
            }
            return
        }
        if (other != null && "include" !in extensions) throw OtherFiltersException(other)
        val text = try {
            SieveScript.build(next, extensions, emptyList())
        } catch (e: IllegalArgumentException) {
            throw PermanentFailureException(e.message ?: "the server can't run these filters", e)
        }
        val blobId = c.upload(text.toByteArray(Charsets.UTF_8), SIEVE_TYPE)
        if (ours == null) {
            set(
                mapOf(
                    "create" to buildJsonObject { put("s", buildJsonObject { put("name", SieveScript.NAME); put("blobId", blobId) }) },
                    "onSuccessActivateScript" to "#s",
                ),
            )
        } else {
            set(
                mapOf("update" to buildJsonObject { put(ours.id, buildJsonObject { put("blobId", blobId) }) }) +
                    (if (ours.active) emptyMap() else mapOf("onSuccessActivateScript" to ours.id)),
            )
        }
    }

    private suspend fun scripts(): List<Script> =
        c.call("SieveScript/get" to buildJsonObject { put("ids", JsonNull) }, extra = listOf(JmapClient.SIEVE))
            .getValue("c0").array("list").mapNotNull { it.asObject() }.mapNotNull { s ->
                Script(
                    id = s.string("id") ?: return@mapNotNull null,
                    name = s.string("name").orEmpty(),
                    blobId = s.string("blobId"),
                    active = s["isActive"]?.jsonPrimitive?.booleanOrNull == true,
                )
            }

    /** SieveScript/set with [args]; the server checks a script before taking it and says why it won't. */
    private suspend fun set(args: Map<String, Any>) {
        val body = buildJsonObject {
            for ((k, v) in args) {
                when (v) {
                    is JsonObject -> put(k, v)
                    is String -> put(k, v)
                    is Boolean -> put(k, v)
                }
            }
        }
        val r = c.call("SieveScript/set" to body, extra = listOf(JmapClient.SIEVE)).getValue("c0")
        for (field in listOf("notCreated", "notUpdated")) {
            r.obj(field)?.takeIf { it.isNotEmpty() }?.let { throw PermanentFailureException("the server refused the filter: $it") }
        }
    }

    private companion object {
        const val SIEVE_TYPE = "application/sieve"
    }
}
