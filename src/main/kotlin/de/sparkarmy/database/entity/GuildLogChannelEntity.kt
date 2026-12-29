package de.sparkarmy.database.entity

import de.sparkarmy.database.table.GuildLogChannels
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

class GuildLogChannelEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<GuildLogChannelEntity>(GuildLogChannels)

    var guildId by GuildLogChannels.guildId
    var channelId by GuildLogChannels.channelId
    var type by GuildLogChannels.type
}
