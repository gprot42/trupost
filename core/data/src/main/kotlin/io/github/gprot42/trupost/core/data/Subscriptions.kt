package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.database.dao.MessageDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class SubscriptionInfo(
    val address: String,
    val name: String,
    val messageCount: Int,
    val latestAt: Long,
    val accountId: String,
    val options: UnsubscribeOptions,
)

@Singleton
class SubscriptionsRepository @Inject constructor(messageDao: MessageDao) {
    /** Senders with a usable unsubscribe method, most frequent first. */
    val subscriptions: Flow<List<SubscriptionInfo>> = messageDao.observeSubscriptions().map { rows ->
        rows.mapNotNull { r ->
            val options = UnsubscribeOptions.parse(r.listUnsubscribe, r.listUnsubscribePost) ?: return@mapNotNull null
            SubscriptionInfo(r.fromAddress, r.fromName?.takeIf { it.isNotBlank() } ?: r.fromAddress, r.messageCount, r.latestAt, r.accountId, options)
        }
    }
}
