package de.sparkarmy.database.entity

import de.sparkarmy.database.table.ReactionRoleTargetChannels
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.Entity
import org.jetbrains.exposed.v1.dao.EntityClass

class ReactionRoleTargetChannel(id: EntityID<Long>) : Entity<Long>(id) {
    companion object : EntityClass<Long, ReactionRoleTargetChannel>(ReactionRoleTargetChannels)

    var reactionRoleId by ReactionRoleTargetChannels.reactionRoleId
    var channelId by ReactionRoleTargetChannels.channelId
}
