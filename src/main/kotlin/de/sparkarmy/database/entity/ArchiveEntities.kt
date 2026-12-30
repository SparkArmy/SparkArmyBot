package de.sparkarmy.database.entity

import de.sparkarmy.database.table.ArchiveConfigs
import de.sparkarmy.database.table.ArchivedChannels
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: the archive category of a server. */
class ArchiveConfigEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<ArchiveConfigEntity>(ArchiveConfigs)

    var guildId by ArchiveConfigs.guildId
    var categoryId by ArchiveConfigs.categoryId
}

/** Added: an archived channel and how it was before. */
class ArchivedChannelEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<ArchivedChannelEntity>(ArchivedChannels)

    var guildId by ArchivedChannels.guildId
    var channelId by ArchivedChannels.channelId
    var categoryId by ArchivedChannels.categoryId
    var overrides by ArchivedChannels.overrides
}
