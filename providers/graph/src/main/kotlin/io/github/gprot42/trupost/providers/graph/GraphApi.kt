package io.github.gprot42.trupost.providers.graph

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

/** Microsoft Graph v1.0 mail surface. Every request asks for immutable IDs, so a message keeps its ID when moved. */
@Suppress("TooManyFunctions") // one function per Graph endpoint
interface GraphApi {
    @GET("me")
    suspend fun me(@Header("Authorization") auth: String): GraphUser

    /** Out-of-office reply. Needs MailboxSettings.ReadWrite. */
    @GET("me/mailboxSettings/automaticRepliesSetting")
    suspend fun autoReplies(@Header("Authorization") auth: String): GraphAutoReplies

    @PATCH("me/mailboxSettings")
    suspend fun setMailboxSettings(@Header("Authorization") auth: String, @Body body: GraphMailboxSettings)

    /** Top-level folders. */
    @GET("me/mailFolders")
    suspend fun folders(@Header("Authorization") auth: String, @Query("\$top") top: Int = 200): FolderPage

    @GET("me/mailFolders/{folder}")
    suspend fun folder(@Header("Authorization") auth: String, @Path("folder") wellKnown: String): GraphFolder

    @POST("me/mailFolders")
    suspend fun createFolder(@Header("Authorization") auth: String, @Body folder: GraphFolderName): GraphFolder

    @PATCH("me/mailFolders/{id}")
    suspend fun renameFolder(@Header("Authorization") auth: String, @Path("id") id: String, @Body folder: GraphFolderName): GraphFolder

    /** Inbox rules. Needs MailboxSettings.ReadWrite, which out-of-office already asks for. */
    @GET("me/mailFolders/inbox/messageRules")
    suspend fun messageRules(@Header("Authorization") auth: String): RulePage

    @POST("me/mailFolders/inbox/messageRules")
    suspend fun createMessageRule(@Header("Authorization") auth: String, @Body rule: GraphRule): GraphRule

    @DELETE("me/mailFolders/inbox/messageRules/{id}")
    suspend fun deleteMessageRule(@Header("Authorization") auth: String, @Path("id") id: String)

    /** Outlook moves a deleted folder to Deleted Items. */
    @DELETE("me/mailFolders/{id}")
    suspend fun deleteFolder(@Header("Authorization") auth: String, @Path("id") id: String)

    /** First page or a nextLink/deltaLink returned by a previous page. */
    @GET
    suspend fun delta(@Header("Authorization") auth: String, @Url url: String): MessagePage

    @GET("me/messages/{id}")
    suspend fun message(@Header("Authorization") auth: String, @Path("id") id: String, @Query("\$select") select: String): GraphMessage

    @GET("me/messages/{id}/attachments")
    suspend fun attachments(
        @Header("Authorization") auth: String,
        @Path("id") id: String,
        @Query("\$select") select: String = "id,name,contentType,size,isInline",
    ): AttachmentPage

    @Streaming
    @GET("me/messages/{id}/attachments/{attachmentId}/\$value")
    suspend fun attachmentBytes(@Header("Authorization") auth: String, @Path("id") id: String, @Path("attachmentId") attachmentId: String): ResponseBody

    @PATCH("me/messages/{id}")
    suspend fun update(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: JsonObject): GraphMessage

    @POST("me/messages/{id}/move")
    suspend fun move(@Header("Authorization") auth: String, @Path("id") id: String, @Body body: MoveRequest): GraphMessage

    /** Body is the base64-encoded RFC 5322 message with Content-Type text/plain (Graph's MIME send). */
    /** A new draft from a whole MIME message (base64, sent as text/plain). Graph can't update one this way. */
    @POST("me/messages")
    suspend fun createDraftMime(@Header("Authorization") auth: String, @Body mime: RequestBody): GraphMessage

    @GET("me/mailFolders/drafts/messages")
    suspend fun drafts(@Header("Authorization") auth: String, @Query("\$select") select: String = "id,changeKey", @Query("\$top") top: Int = 100): MessagePage

    @Streaming
    @GET("me/messages/{id}/\$value")
    suspend fun mime(@Header("Authorization") auth: String, @Path("id") id: String): ResponseBody

    @DELETE("me/messages/{id}")
    suspend fun delete(@Header("Authorization") auth: String, @Path("id") id: String)

    @POST("me/sendMail")
    suspend fun sendMime(@Header("Authorization") auth: String, @Body mime: RequestBody)

    @GET("me/messages")
    suspend fun search(
        @Header("Authorization") auth: String,
        @Query("\$search") query: String,
        @Query("\$select") select: String,
        @Query("\$top") top: Int,
    ): MessagePage

    companion object {
        const val BASE_URL = "https://graph.microsoft.com/v1.0/"
        const val SELECT = "id,conversationId,subject,bodyPreview,receivedDateTime,isRead,hasAttachments," +
            "internetMessageId,from,toRecipients,ccRecipients,replyTo,flag,parentFolderId,isReadReceiptRequested"

        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

        fun create(client: OkHttpClient, baseUrl: String = BASE_URL): GraphApi {
            val withPrefer = client.newBuilder().addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("Prefer", "IdType=\"ImmutableId\", odata.maxpagesize=100")
                        .build(),
                )
            }.build()
            return Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(withPrefer)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(GraphApi::class.java)
        }
    }
}

@Serializable
data class GraphUser(val mail: String? = null, val userPrincipalName: String? = null, val displayName: String? = null)

@Serializable
data class GraphFolder(
    val id: String,
    val displayName: String? = null,
    val isHidden: Boolean? = null,
    val totalItemCount: Int? = null,
    val childFolderCount: Int? = null,
)

@Serializable
data class GraphFolderName(val displayName: String)

@Serializable
data class RulePage(val value: List<GraphRule> = emptyList())

/** An inbox rule; the app only makes "from this sender, delete" (to Deleted Items) rules. */
@Serializable
data class GraphRule(
    val id: String? = null,
    val displayName: String,
    // Nullable, not defaulted: the encoder leaves out values equal to their default, and Graph needs these.
    val sequence: Int? = null,
    val isEnabled: Boolean? = null,
    val conditions: RuleConditions? = null,
    val actions: RuleActions? = null,
)

@Serializable
data class RuleConditions(val fromAddresses: List<Recipient>? = null)

@Serializable
data class RuleActions(val delete: Boolean? = null, val stopProcessingRules: Boolean? = null)

@Serializable
// No default for timeZone: the JSON encoder drops fields equal to their default, and Graph needs it.
data class GraphDateTime(val dateTime: String, val timeZone: String)

/** status: disabled, alwaysEnabled or scheduled. externalAudience: none, contactsOnly or all. */
@Serializable
data class GraphAutoReplies(
    val status: String,
    val externalAudience: String? = null,
    val internalReplyMessage: String? = null,
    val externalReplyMessage: String? = null,
    val scheduledStartDateTime: GraphDateTime? = null,
    val scheduledEndDateTime: GraphDateTime? = null,
)

@Serializable
data class GraphMailboxSettings(val automaticRepliesSetting: GraphAutoReplies)

@Serializable
data class FolderPage(val value: List<GraphFolder> = emptyList())

@Serializable
data class MessagePage(
    val value: List<GraphMessage> = emptyList(),
    @SerialName("@odata.nextLink") val nextLink: String? = null,
    @SerialName("@odata.deltaLink") val deltaLink: String? = null,
)

@Serializable
data class GraphMessage(
    val id: String,
    val conversationId: String? = null,
    val subject: String? = null,
    val bodyPreview: String? = null,
    val receivedDateTime: String? = null,
    val isRead: Boolean? = null,
    val hasAttachments: Boolean? = null,
    val internetMessageId: String? = null,
    /** Changes whenever the message does; tells an edited draft from an unchanged one. */
    val changeKey: String? = null,
    val from: Recipient? = null,
    val toRecipients: List<Recipient>? = null,
    val ccRecipients: List<Recipient>? = null,
    val replyTo: List<Recipient>? = null,
    val flag: FollowupFlag? = null,
    val parentFolderId: String? = null,
    val body: ItemBody? = null,
    val internetMessageHeaders: List<InternetHeader>? = null,
    val isReadReceiptRequested: Boolean? = null,
    @SerialName("@removed") val removed: Removed? = null,
)

@Serializable
data class InternetHeader(val name: String, val value: String)

@Serializable
data class Recipient(val emailAddress: EmailAddressDto? = null)

@Serializable
data class EmailAddressDto(val name: String? = null, val address: String? = null)

@Serializable
data class FollowupFlag(val flagStatus: String? = null)

@Serializable
data class ItemBody(val contentType: String? = null, val content: String? = null)

@Serializable
data class Removed(val reason: String? = null)

@Serializable
data class AttachmentPage(val value: List<GraphAttachment> = emptyList())

@Serializable
data class GraphAttachment(
    val id: String,
    val name: String? = null,
    val contentType: String? = null,
    val size: Long = 0,
    val isInline: Boolean = false,
)

@Serializable
data class MoveRequest(val destinationId: String)
