package de.sparkarmy.database.entity

import de.sparkarmy.database.table.Guilds
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.Entity
import org.jetbrains.exposed.v1.dao.EntityClass

@Suppress("unused")
class Guild(id: EntityID<Long>): Entity<Long>(id) {
    companion object : EntityClass<Long, Guild>(Guilds)

    var guildName by Guilds.guildName
    var guildIcon by Guilds.guildIcon
    var guildOwner by Guilds.guildOwnerId
    var guildFlags by Guilds.guildFlags
    var guildFeatures by Guilds.features
    // Added
    var leftAt by Guilds.leftAt
    var language: Int? by Guilds.language
//    var guildPunishmentConfig by optionalRelated(GuildPunishmentConfig)
}