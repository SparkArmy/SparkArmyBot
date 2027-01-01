package de.sparkarmy.database.entity

import de.sparkarmy.database.table.WordFilterConfigs
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: the word filter settings of a server. */
class WordFilterConfigEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<WordFilterConfigEntity>(WordFilterConfigs)

    var guildId by WordFilterConfigs.guildId
    var ruleId by WordFilterConfigs.ruleId
    var alertChannelId by WordFilterConfigs.alertChannelId
    var timeoutSeconds by WordFilterConfigs.timeoutSeconds
    var exemptRoleIds by WordFilterConfigs.exemptRoleIds
    var exemptChannelIds by WordFilterConfigs.exemptChannelIds
}
