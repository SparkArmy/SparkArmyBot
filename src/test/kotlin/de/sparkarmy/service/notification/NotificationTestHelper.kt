package de.sparkarmy.service.notification

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.notification.NotificationPlatform
import de.sparkarmy.service.notification.NotificationService.Notification
import java.time.Instant
import java.util.EnumSet

internal const val GUILD = 1L
internal const val TARGET = 2L

/** Added: a server which may use notifications, or not. */
internal suspend fun DBContext.guild(id: Long = GUILD, feature: GuildFeature = GuildFeature.NOTIFICATIONS) = doTransaction {
    Guild.new(id) {
        guildName = "server"
        guildOwner = 0L
        guildFeatures = EnumSet.of(feature)
    }
}

internal fun notification(
    platform: NotificationPlatform,
    sourceId: String,
    guildId: Long = GUILD,
    createdAt: Instant = Instant.now().minusSeconds(3600)
) = Notification(
    guildId = guildId, platform = platform, sourceId = sourceId, sourceName = "old name", channelId = TARGET, createdAt = createdAt
)
