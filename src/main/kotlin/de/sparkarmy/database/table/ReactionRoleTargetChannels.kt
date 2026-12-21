package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

object ReactionRoleTargetChannels : IdTable<Long>("table_reaction_role_target_channel") {
    override val id = long("id").entityId().autoIncrement()
    val reactionRoleId = long("reaction_role_id")
    val channelId = long("channel_id")

    override val primaryKey = PrimaryKey(id, name = "table_reaction_role_target_channel_id_pk")
}
