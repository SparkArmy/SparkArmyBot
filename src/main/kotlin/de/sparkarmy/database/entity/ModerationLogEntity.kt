package de.sparkarmy.database.entity

import de.sparkarmy.database.table.ModerationLogs
import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

class ModerationLogEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<ModerationLogEntity>(ModerationLogs)

    var guildId by ModerationLogs.guildId
    var targetUserId by ModerationLogs.targetUserId
    var executorUserId by ModerationLogs.executorUserId
    var logSource by ModerationLogs.logSource
    var logActionType by ModerationLogs.logActionType
    var roleId by ModerationLogs.roleId
    var reason by ModerationLogs.reason
    var durationMinutes by ModerationLogs.durationMinutes
    var executedAt by ModerationLogs.executedAt
    var revertedBy by ModerationLogs.revertedBy
    var revertedAt by ModerationLogs.revertedAt
    var revertReason by ModerationLogs.revertReason
    // Added: punishments.
    var expiresAt by ModerationLogs.expiresAt
    var endedAt by ModerationLogs.endedAt
    var channelId by ModerationLogs.channelId
    var appealedAt by ModerationLogs.appealedAt
}
