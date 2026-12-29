package de.sparkarmy.database.entity

import de.sparkarmy.database.table.DataDeletionRequests
import de.sparkarmy.model.honeypot.DeletionStatus
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

class DataDeletionRequestEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<DataDeletionRequestEntity>(DataDeletionRequests)

    var userId by DataDeletionRequests.userId
    var guildId by DataDeletionRequests.guildId
    var deletionStatus by DataDeletionRequests.deletionStatus
    var requestedAt by DataDeletionRequests.requestedAt
    var processedAt by DataDeletionRequests.processedAt
    var processedBy by DataDeletionRequests.processedBy
    var reason by DataDeletionRequests.reason
    // Added: log message with the buttons.
    var logChannelId by DataDeletionRequests.logChannelId
    var logMessageId by DataDeletionRequests.logMessageId
}
