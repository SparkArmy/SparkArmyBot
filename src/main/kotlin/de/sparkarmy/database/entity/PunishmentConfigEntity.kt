package de.sparkarmy.database.entity

import de.sparkarmy.database.table.PunishmentConfigs
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: punishment settings of a guild. */
class PunishmentConfigEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<PunishmentConfigEntity>(PunishmentConfigs)

    var warnRoleId by PunishmentConfigs.warnRoleId
    var muteRoleId by PunishmentConfigs.muteRoleId
    var appealChannelId by PunishmentConfigs.appealChannelId
    var appealLink by PunishmentConfigs.appealLink
}
