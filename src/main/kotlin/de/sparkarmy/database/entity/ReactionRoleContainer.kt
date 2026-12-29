package de.sparkarmy.database.entity

import de.sparkarmy.database.table.ReactionRoleContainers
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.Entity
import org.jetbrains.exposed.v1.dao.EntityClass

class ReactionRoleContainer(id: EntityID<Long>) : Entity<Long>(id) {
    companion object : EntityClass<Long, ReactionRoleContainer>(ReactionRoleContainers)

    var guildId by ReactionRoleContainers.guildId
    var messageId by ReactionRoleContainers.messageId
    var draftGroupId by ReactionRoleContainers.draftGroupId
    var title by ReactionRoleContainers.title
    var description by ReactionRoleContainers.description
}
