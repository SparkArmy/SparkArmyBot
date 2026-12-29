package de.sparkarmy.service.logging

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.GuildLogChannelEntity
import de.sparkarmy.database.table.GuildLogChannels
import de.sparkarmy.model.LogChannelType
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq

private val log = KotlinLogging.logger { }

@BService
class LoggingService(private val dbContext: DBContext) {

    suspend fun setLogChannel(
        guildId: Long,
        channelId: Long,
        type: LogChannelType = LogChannelType.GENERAL
    ) = dbContext.doTransaction {
        val existing = GuildLogChannelEntity.find {
            (GuildLogChannels.guildId eq guildId) and
                (GuildLogChannels.type eq type.ordinal)
        }.firstOrNull()

        if (existing != null) {
            existing.channelId = channelId
        } else {
            GuildLogChannelEntity.new {
                this.guildId = guildId
                this.channelId = channelId
                this.type = type.ordinal
            }
        }
    }

    suspend fun removeLogChannel(
        guildId: Long,
        type: LogChannelType = LogChannelType.GENERAL
    ) = dbContext.doTransaction {
        GuildLogChannelEntity.find {
            (GuildLogChannels.guildId eq guildId) and
                (GuildLogChannels.type eq type.ordinal)
        }.forEach { it.delete() }
    }

    suspend fun getLogChannel(
        guildId: Long,
        type: LogChannelType = LogChannelType.GENERAL
    ): Long? = dbContext.doTransaction {
        GuildLogChannelEntity.find {
            (GuildLogChannels.guildId eq guildId) and
                (GuildLogChannels.type eq type.ordinal)
        }.firstOrNull()?.channelId
    }
}
