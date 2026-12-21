package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.dao.id.IdTable

object ReactionRoles : IdTable<Long>("table_reaction_role") {
    override val id = long("pk_rr_id").entityId().autoIncrement()
    val guildId = reference("fk_rr_guild_id", Guilds,onDelete = ReferenceOption.CASCADE,onUpdate = ReferenceOption.CASCADE)
    val messageId = long("rr_message_id")
    val channelId = long("rr_channel_id")
    val roleId = long("rr_role_id")
    val emoji  = varchar("rr_emoji", 100).nullable()
    val description = varchar("rr_description", 500).nullable()
    val buttonText = varchar("rr_button_text", 80).nullable()
    val draftGroupId = varchar("rr_draft_group_id", 255).nullable()
    val status = varchar("rr_status", 50).default("DRAFT")
    val label = varchar("rr_label", 100).nullable()
    val isConfigured = bool("rr_is_configured").default(false)
    val sourceMessageId = long("rr_source_message_id").nullable()
    val draftChannelId = long("rr_draft_channel_id").nullable()
    val draftMessageId = long("rr_draft_message_id").nullable()

    override val primaryKey = PrimaryKey(id, name = "table_reaction_role_id_pk")
}
