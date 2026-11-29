package io.github.gprot42.trupost.providers.gmail

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query

/** Minimal Gmail REST v1 surface. Every call takes the access token so one client serves all accounts. */
@Suppress("TooManyFunctions") // one function per Gmail endpoint
interface GmailApi {

    @GET("gmail/v1/users/me/profile")
    suspend fun profile(@Header("Authorization") auth: String): GmailProfile

    @GET("gmail/v1/users/me/messages")
    suspend fun listMessages(
        @Header("Authorization") auth: String,
        @Query("q") query: String?,
        @Query("pageToken") pageToken: String? = null,
        @Query("maxResults") maxResults: Int = 500,
        @Query("labelIds") labelIds: String? = null,
        @Query("includeSpamTrash") includeSpamTrash: Boolean? = null,
    ): ListMessagesResponse

    @GET("gmail/v1/users/me/labels")
    suspend fun labels(@Header("Authorization") auth: String): LabelsResponse

    @POST("gmail/v1/users/me/labels")
    suspend fun createLabel(@Header("Authorization") auth: String, @Body label: NewLabel): GmailLabel

    @PATCH("gmail/v1/users/me/labels/{id}")
    suspend fun renameLabel(@Header("Authorization") auth: String, @Path("id") id: String, @Body label: NewLabel): GmailLabel

    /** Filters that act on mail as it arrives. Changing them needs gmail.settings.basic. */
    @GET("gmail/v1/users/me/settings/filters")
    suspend fun filters(@Header("Authorization") auth: String): FiltersResponse

    @POST("gmail/v1/users/me/settings/filters")
    suspend fun createFilter(@Header("Authorization") auth: String, @Body filter: GmailFilter): GmailFilter

    /** Removes one filter (not mail): only ever one the app made to block a sender. */
    @DELETE("gmail/v1/users/me/settings/filters/{id}")
    suspend fun deleteFilter(@Header("Authorization") auth: String, @Path("id") id: String)

    /** Takes the label off every message; the messages themselves stay. */
    @DELETE("gmail/v1/users/me/labels/{id}")
    suspend fun deleteLabel(@Header("Authorization") auth: String, @Path("id") id: String)

    /** Verified addresses you can send from. Readable with gmail.modify. */
    @GET("gmail/v1/users/me/settings/sendAs")
    suspend fun sendAs(@Header("Authorization") auth: String): SendAsResponse

    /** Out-of-office reply. Reading works with gmail.modify; changing it needs gmail.settings.basic. */
    @GET("gmail/v1/users/me/settings/vacation")
    suspend fun vacation(@Header("Authorization") auth: String): GmailVacation

    @PUT("gmail/v1/users/me/settings/vacation")
    suspend fun setVacation(@Header("Authorization") auth: String, @Body body: GmailVacation): GmailVacation

    @GET("gmail/v1/users/me/messages/{id}")
    suspend fun getMessage(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Query("format") format: String,
        @Query("metadataHeaders") metadataHeaders: List<String>? = null,
    ): GmailMessage

    @GET("gmail/v1/users/me/history")
    suspend fun listHistory(
        @Header("Authorization") auth: String,
        @Query("startHistoryId") startHistoryId: String,
        @Query("pageToken") pageToken: String? = null,
        @Query("maxResults") maxResults: Int = 500,
    ): ListHistoryResponse

    @GET("gmail/v1/users/me/messages/{messageId}/attachments/{id}")
    suspend fun getAttachment(
        @Header("Authorization") auth: String,
        @Path("messageId") messageId: String,
        @Path("id") attachmentId: String,
    ): MessagePartBody

    @POST("gmail/v1/users/me/messages/batchModify")
    suspend fun batchModify(@Header("Authorization") auth: String, @Body body: BatchModifyRequest)

    @POST("gmail/v1/users/me/messages/{id}/trash")
    suspend fun trash(@Header("Authorization") auth: String, @Path("id") id: String): MessageRef

    @POST("gmail/v1/users/me/messages/{id}/untrash")
    suspend fun untrash(@Header("Authorization") auth: String, @Path("id") id: String): MessageRef

    /** Drafts carry only IDs here: the draft's own, and its message's (which changes with every edit). */
    @GET("gmail/v1/users/me/drafts")
    suspend fun listDrafts(@Header("Authorization") auth: String, @Query("maxResults") maxResults: Int = 100): DraftsResponse

    @GET("gmail/v1/users/me/drafts/{id}")
    suspend fun getDraft(@Header("Authorization") auth: String, @Path("id") id: String, @Query("format") format: String = "raw"): GmailDraft

    @POST("gmail/v1/users/me/drafts")
    suspend fun createDraft(@Header("Authorization") auth: String, @Body body: DraftRequest): GmailDraft

    @PUT("gmail/v1/users/me/drafts/{id}")
    suspend fun updateDraft(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: DraftRequest): GmailDraft

    @DELETE("gmail/v1/users/me/drafts/{id}")
    suspend fun deleteDraft(@Header("Authorization") auth: String, @Path("id") id: String)

    @POST("gmail/v1/users/me/messages/send")
    suspend fun send(@Header("Authorization") auth: String, @Body body: SendRequest): MessageRef

    companion object {
        const val BASE_URL = "https://gmail.googleapis.com/"
        const val FORMAT_METADATA = "metadata"
        const val FORMAT_FULL = "full"
        const val FORMAT_RAW = "raw"

        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        fun create(client: OkHttpClient, baseUrl: String = BASE_URL): GmailApi = Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(GmailApi::class.java)
    }
}

@Serializable
data class LabelsResponse(val labels: List<GmailLabel>? = null)

/** type is "system" (INBOX, SPAM…) or "user". */
@Serializable
data class GmailLabel(val id: String, val name: String, val type: String? = null)

/** A label to make or rename. Gmail shows a new label in its list and on messages unless told otherwise. */
@Serializable
data class NewLabel(val name: String)

@Serializable
data class FiltersResponse(val filter: List<GmailFilter>? = null)

@Serializable
data class GmailFilter(val id: String? = null, val criteria: FilterCriteria? = null, val action: FilterAction? = null)

@Serializable
data class FilterCriteria(
    val from: String? = null,
    val to: String? = null,
    val subject: String? = null,
    val query: String? = null,
    val negatedQuery: String? = null,
    val hasAttachment: Boolean? = null,
)

@Serializable
data class FilterAction(val addLabelIds: List<String>? = null, val removeLabelIds: List<String>? = null, val forward: String? = null)

@Serializable
data class SendAsResponse(val sendAs: List<GmailSendAs>? = null)

@Serializable
data class GmailSendAs(
    val sendAsEmail: String,
    val displayName: String? = null,
    val isPrimary: Boolean? = null,
    /** "accepted" once verified; aliases still pending can't be sent from. */
    val verificationStatus: String? = null,
)

@Serializable
data class GmailVacation(
    // No default: the JSON encoder drops fields equal to their default, and "false" must be sent to switch it off.
    val enableAutoReply: Boolean,
    val responseSubject: String? = null,
    val responseBodyPlainText: String? = null,
    val restrictToContacts: Boolean? = null,
    val restrictToDomain: Boolean? = null,
    /** Epoch millis as strings. */
    val startTime: String? = null,
    val endTime: String? = null,
)

@Serializable
data class GmailProfile(val emailAddress: String, val historyId: String, val messagesTotal: Long? = null)

@Serializable
data class MessageRef(val id: String, val threadId: String? = null)

@Serializable
data class ListMessagesResponse(
    val messages: List<MessageRef>? = null,
    val nextPageToken: String? = null,
)

@Serializable
data class GmailMessage(
    val id: String,
    val threadId: String,
    val labelIds: List<String>? = null,
    val snippet: String? = null,
    val historyId: String? = null,
    /** Epoch millis as a string. */
    val internalDate: String? = null,
    val payload: MessagePart? = null,
    /** The whole message, base64url, when asked for with format=raw. */
    val raw: String? = null,
)

@Serializable
data class MessagePart(
    val partId: String? = null,
    val mimeType: String? = null,
    val filename: String? = null,
    val headers: List<MessageHeader>? = null,
    val body: MessagePartBody? = null,
    val parts: List<MessagePart>? = null,
) {
    fun header(name: String): String? = headers?.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value
}

@Serializable
data class MessageHeader(val name: String, val value: String)

@Serializable
data class MessagePartBody(
    val attachmentId: String? = null,
    val size: Long = 0,
    /** base64url */
    val data: String? = null,
)

@Serializable
data class ListHistoryResponse(
    val history: List<History>? = null,
    val nextPageToken: String? = null,
    val historyId: String? = null,
)

@Serializable
data class History(
    val id: String,
    val messagesAdded: List<HistoryMessageChange>? = null,
    val messagesDeleted: List<HistoryMessageChange>? = null,
    val labelsAdded: List<HistoryMessageChange>? = null,
    val labelsRemoved: List<HistoryMessageChange>? = null,
)

@Serializable
data class HistoryMessageChange(val message: MessageRef)

@Serializable
data class BatchModifyRequest(
    val ids: List<String>,
    val addLabelIds: List<String> = emptyList(),
    val removeLabelIds: List<String> = emptyList(),
)

/** [raw] is the full RFC 5322 message, base64url-encoded. */
@Serializable
data class SendRequest(val raw: String, val threadId: String? = null)

@Serializable
data class DraftRequest(val message: SendRequest)

@Serializable
data class DraftsResponse(val drafts: List<GmailDraft>? = null)

@Serializable
data class GmailDraft(val id: String, val message: DraftMessage? = null)

/** [raw] is the whole message, base64url, when asked for with `format=raw`. */
@Serializable
data class DraftMessage(val id: String, val threadId: String? = null, val raw: String? = null)
