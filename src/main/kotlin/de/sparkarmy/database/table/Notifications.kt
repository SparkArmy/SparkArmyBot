package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** Table: table_notification. Added, see V0.6.0.0 for the columns. */
object Notifications : IdTable<Long>("table_notification") {
    override val id = long("pk_ntf_id").entityId().autoIncrement()

    val guildId = long("ntf_guild_id")
    val platform = integer("ntf_platform")
    val sourceId = varchar("ntf_source_id", 64)
    val sourceName = varchar("ntf_source_name", 100)
    val channelId = long("ntf_channel_id")
    val roleId = long("ntf_role_id").nullable()
    val text = varchar("ntf_text", 1000).nullable()
    val createdAt = long("ntf_created_at")
}

/** Table: table_notification_post. Added, see V0.6.0.0 for the columns. */
object NotificationPosts : IdTable<Long>("table_notification_post") {
    override val id = long("pk_ntp_id").entityId().autoIncrement()

    val notificationId = long("ntp_notification_id")
    val contentId = varchar("ntp_content_id", 64)
    val title = varchar("ntp_title", 200)
    val url = varchar("ntp_url", 200)
    val channelId = long("ntp_channel_id")
    val messageId = long("ntp_message_id").nullable()
    val startedAt = long("ntp_started_at")
    val postedAt = long("ntp_posted_at")
    val endedAt = long("ntp_ended_at").nullable()
}

/** Table: table_youtube_subscription. Added, see V0.6.0.0 for the columns. */
object YouTubeSubscriptions : IdTable<Long>("table_youtube_subscription") {
    override val id = long("pk_yts_id").entityId().autoIncrement()

    val channelId = varchar("yts_channel_id", 64)
    val token = varchar("yts_token", 64)
    val secret = varchar("yts_secret", 64)
    val requestedAt = long("yts_requested_at")
    val expiresAt = long("yts_expires_at").nullable()
}
