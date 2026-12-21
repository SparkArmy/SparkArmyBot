package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

object ReactionRolePublishedMessages : IdTable<Long>("table_reaction_role_published_message") {
    override val id = long("id").entityId().autoIncrement()
    val reactionRoleId = long("reaction_role_id")
    val channelId = long("channel_id")
    val messageId = long("message_id")

    override val primaryKey = PrimaryKey(id, name = "table_reaction_role_published_message_id_pk")
}
