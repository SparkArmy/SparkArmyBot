package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/**
 * Table: table_punishment_config
 *
 * Added: roles and appeal channel of /punishment, at most one row per guild (the id is the guild id).
 */
object PunishmentConfigs : IdTable<Long>("table_punishment_config") {
    override val id = long("pk_fk_puc_guild_id").entityId()
    override val primaryKey = PrimaryKey(id)

    val warnRoleId = long("puc_warn_role_id").nullable()
    val muteRoleId = long("puc_mute_role_id").nullable()
    val appealChannelId = long("puc_appeal_channel_id").nullable()
    // Added: used instead of the button in DMs about bans, see V0.4.1.0.
    val appealLink = varchar("puc_appeal_link", 512).nullable()
}
