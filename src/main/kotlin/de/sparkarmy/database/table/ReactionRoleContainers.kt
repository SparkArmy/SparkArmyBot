package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

object ReactionRoleContainers : IdTable<Long>("table_reaction_role_container") {
    override val id = long("pk_rrc_id").entityId().autoIncrement()
    val guildId = long("rrc_guild_id")
    val messageId = long("rrc_message_id")
    val title = varchar("rrc_title", 200).nullable()
    val description = varchar("rrc_description", 1000).nullable()

    override val primaryKey = PrimaryKey(id, name = "table_reaction_role_container_id_pk")
}
