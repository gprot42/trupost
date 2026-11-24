package com.example.mail.providers.gmail

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Query

/** Minimal Gmail REST v1 surface. Every call takes the access token so one client serves all accounts. */
interface GmailApi {

    @GET("gmail/v1/users/me/profile")
    suspend fun profile(@Header("Authorization") auth: String): GmailProfile

    @GET("gmail/v1/users/me/messages")
    suspend fun listMessages(
        @Header("Authorization") auth: String,
        @Query("q") query: String?,
        @Query("pageToken") pageToken: String? = null,
        @Query("maxResults") maxResults: Int = 500,
    ): ListMessagesResponse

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

    @POST("gmail/v1/users/me/messages/send")
    suspend fun send(@Header("Authorization") auth: String, @Body body: SendRequest): MessageRef

    companion object {
        const val BASE_URL = "https://gmail.googleapis.com/"
        const val FORMAT_METADATA = "metadata"
        const val FORMAT_FULL = "full"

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
