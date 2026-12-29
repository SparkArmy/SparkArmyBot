package de.sparkarmy.database.entity

import de.sparkarmy.database.table.NotificationPosts
import de.sparkarmy.database.table.Notifications
import de.sparkarmy.database.table.YouTubeSubscriptions
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: a YouTube channel or Twitch streamer announced on a server. */
class NotificationEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<NotificationEntity>(Notifications)

    var guildId by Notifications.guildId
    var platform by Notifications.platform
    var sourceId by Notifications.sourceId
    var sourceName by Notifications.sourceName
    var channelId by Notifications.channelId
    var roleId by Notifications.roleId
    var text by Notifications.text
    var createdAt by Notifications.createdAt
}

/** Added: a video or stream which was announced. */
class NotificationPostEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<NotificationPostEntity>(NotificationPosts)

    var notificationId by NotificationPosts.notificationId
    var contentId by NotificationPosts.contentId
    var title by NotificationPosts.title
    var url by NotificationPosts.url
    var channelId by NotificationPosts.channelId
    var messageId by NotificationPosts.messageId
    var startedAt by NotificationPosts.startedAt
    var postedAt by NotificationPosts.postedAt
    var endedAt by NotificationPosts.endedAt
}

/** Added: a subscription to a channel at the hub of YouTube. */
class YouTubeSubscriptionEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<YouTubeSubscriptionEntity>(YouTubeSubscriptions)

    var channelId by YouTubeSubscriptions.channelId
    var token by YouTubeSubscriptions.token
    var secret by YouTubeSubscriptions.secret
    var requestedAt by YouTubeSubscriptions.requestedAt
    var expiresAt by YouTubeSubscriptions.expiresAt
}
