package de.sparkarmy.database.entity

import de.sparkarmy.database.table.HoneypotConfigs
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

class HoneypotConfigEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<HoneypotConfigEntity>(HoneypotConfigs)

    var guildId by HoneypotConfigs.guildId
    var channelId by HoneypotConfigs.channelId
    // Changed with the column: Boolean instead of Int.
    var enabled: Boolean by HoneypotConfigs.enabled
    var content by HoneypotConfigs.content
    var imageUrl by HoneypotConfigs.imageUrl
    var actionType by HoneypotConfigs.actionType
    var roleId by HoneypotConfigs.roleId
    var timeoutMinutes by HoneypotConfigs.timeoutMinutes
    var reason by HoneypotConfigs.reason
    // Added: comma-separated role ids, converted to a set by HoneypotService.
    var exemptRoleIds by HoneypotConfigs.exemptRoleIds
    // Added: counter and DM.
    var hits by HoneypotConfigs.hits
    var messageId by HoneypotConfigs.messageId
    var notifyUser by HoneypotConfigs.notifyUser
    var inviteLink by HoneypotConfigs.inviteLink
    var createdAt by HoneypotConfigs.createdAt
    var updatedAt by HoneypotConfigs.updatedAt
}
