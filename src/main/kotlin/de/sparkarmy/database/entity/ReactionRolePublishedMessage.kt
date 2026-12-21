package de.sparkarmy.database.entity

import de.sparkarmy.database.table.ReactionRolePublishedMessages
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.Entity
import org.jetbrains.exposed.v1.dao.EntityClass

class ReactionRolePublishedMessage(id: EntityID<Long>) : Entity<Long>(id) {
    companion object : EntityClass<Long, ReactionRolePublishedMessage>(ReactionRolePublishedMessages)

    var reactionRoleId by ReactionRolePublishedMessages.reactionRoleId
    var channelId by ReactionRolePublishedMessages.channelId
    var messageId by ReactionRolePublishedMessages.messageId
}
