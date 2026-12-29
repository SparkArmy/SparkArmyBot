package de.sparkarmy.service.notification

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.entity.NotificationEntity
import de.sparkarmy.database.entity.NotificationPostEntity
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.database.table.NotificationPosts
import de.sparkarmy.database.table.Notifications
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.notification.NotificationPlatform
import io.github.freya022.botcommands.api.core.service.annotations.BService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.less
import java.time.Duration
import java.time.Instant

/** Added: stores notifications and what they already posted. */
@BService
class NotificationService(private val dbContext: DBContext) {

    data class Notification(
        /** 0 until it is saved. */
        val id: Long = 0,
        val guildId: Long,
        val platform: NotificationPlatform,
        val sourceId: String,
        val sourceName: String,
        val channelId: Long,
        val roleId: Long? = null,
        val text: String? = null,
        val createdAt: Instant = Instant.now()
    )

    /** A stream which was announced and has not ended yet. */
    data class OpenPost(
        val id: Long,
        val notification: Notification,
        val contentId: String,
        val title: String,
        val url: String,
        val channelId: Long,
        val messageId: Long?,
        val startedAt: Instant
    )

    // YouTube often reports the same video twice at once.
    private val claimMutex = Mutex()

    suspend fun save(notification: Notification): Notification = dbContext.doTransaction {
        val row = if (notification.id == 0L) null else NotificationEntity.findById(notification.id)
        if (row != null) {
            row.channelId = notification.channelId
            row.roleId = notification.roleId
            row.text = notification.text
            row.toDto()
        } else {
            NotificationEntity.new {
                guildId = notification.guildId
                platform = notification.platform.ordinal
                sourceId = notification.sourceId
                sourceName = notification.sourceName.take(MAX_NAME_LENGTH)
                channelId = notification.channelId
                roleId = notification.roleId
                text = notification.text
                createdAt = notification.createdAt.toEpochMilli()
            }.also { it.flush() }.toDto()
        }
    }

    suspend fun find(id: Long, guildId: Long): Notification? = dbContext.doTransaction {
        NotificationEntity.findById(id)?.takeIf { it.guildId == guildId }?.toDto()
    }

    suspend fun list(guildId: Long): List<Notification> = dbContext.doTransaction {
        NotificationEntity.find { Notifications.guildId eq guildId }.map { it.toDto() }.sortedBy { it.id }
    }

    suspend fun delete(id: Long) = dbContext.doTransaction { NotificationEntity.findById(id)?.delete() }

    /** Notifications of all servers which have the feature, optionally only those about [sourceId]. */
    suspend fun findActive(platform: NotificationPlatform, sourceId: String? = null): List<Notification> =
        dbContext.doTransaction {
            NotificationEntity.find {
                val samePlatform = Notifications.platform eq platform.ordinal
                if (sourceId == null) samePlatform else samePlatform and (Notifications.sourceId eq sourceId)
            }.map { it.toDto() }
                .groupBy { it.guildId }
                .filterKeys { guildId ->
                    Guild.find { Guilds.id eq guildId }.firstOrNull()
                        ?.guildFeatures?.contains(GuildFeature.NOTIFICATIONS) == true
                }
                .values.flatten()
        }

    /** Channels can be renamed. */
    suspend fun rename(platform: NotificationPlatform, sourceId: String, name: String) = dbContext.doTransaction {
        NotificationEntity.find {
            (Notifications.platform eq platform.ordinal) and (Notifications.sourceId eq sourceId)
        }.forEach { if (it.sourceName != name) it.sourceName = name.take(MAX_NAME_LENGTH) }
    }

    /** Reserves a video or stream before it is posted. Returns null if that happened before. */
    suspend fun claim(notification: Notification, content: Content): Long? = claimMutex.withLock {
        dbContext.doTransaction {
            val known = NotificationPostEntity.find {
                (NotificationPosts.notificationId eq notification.id) and (NotificationPosts.contentId eq content.id)
            }.firstOrNull()
            if (known != null) return@doTransaction null
            NotificationPostEntity.new {
                notificationId = notification.id
                contentId = content.id
                title = content.title.take(MAX_TITLE_LENGTH)
                url = content.url
                channelId = notification.channelId
                startedAt = content.publishedAt.toEpochMilli()
                postedAt = Instant.now().toEpochMilli()
            }.also { it.flush() }.id.value
        }
    }

    suspend fun setMessage(postId: Long, messageId: Long) = dbContext.doTransaction {
        NotificationPostEntity.findById(postId)?.messageId = messageId
    }

    /** After a failure, so it can be tried again. */
    suspend fun release(postId: Long) = dbContext.doTransaction { NotificationPostEntity.findById(postId)?.delete() }

    suspend fun findOpenStreams(): List<OpenPost> = dbContext.doTransaction {
        NotificationPostEntity.find { NotificationPosts.endedAt.isNull() }.mapNotNull { post ->
            val notification = NotificationEntity.findById(post.notificationId)
                ?.takeIf { it.platform == NotificationPlatform.TWITCH.ordinal }
                ?: return@mapNotNull null
            OpenPost(
                post.id.value, notification.toDto(), post.contentId, post.title, post.url, post.channelId, post.messageId,
                Instant.ofEpochMilli(post.startedAt)
            )
        }
    }

    suspend fun markEnded(postId: Long) = dbContext.doTransaction {
        NotificationPostEntity.findById(postId)?.endedAt = Instant.now().toEpochMilli()
    }

    /** Older videos are never posted, so there is no need to remember them. */
    suspend fun cleanUp() = dbContext.doTransaction {
        val limit = Instant.now().minus(KEEP_POSTS).toEpochMilli()
        NotificationPostEntity.find { NotificationPosts.postedAt less limit }.forEach { it.delete() }
    }

    private fun NotificationEntity.toDto() = Notification(
        id = id.value,
        guildId = guildId,
        platform = NotificationPlatform.entries[platform],
        sourceId = sourceId,
        sourceName = sourceName,
        channelId = channelId,
        roleId = roleId,
        text = text,
        createdAt = Instant.ofEpochMilli(createdAt)
    )

    companion object {
        const val MAX_TEXT_LENGTH = 1000
        private const val MAX_NAME_LENGTH = 100
        private const val MAX_TITLE_LENGTH = 200
        private val KEEP_POSTS = Duration.ofDays(30)
    }
}
