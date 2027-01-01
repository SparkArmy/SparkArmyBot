package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/**
 * Table: table_honeypot_config
 *
 * Stores the configuration for each honeypot channel.
 *
 * Column storage (Exposed 1.6.1 compatible):
 * - hpc_action_type: INTEGER storing HoneypotAction ordinal (0-based).
 *   Convert via HoneypotAction.entries[ordinal] when reading.
 * - hpc_enabled: BOOLEAN.
 * - hpc_created_at / hpc_updated_at: BIGINT storing epoch milliseconds.
 * - UNIQUE constraint on hpc_channel_id defined in Flyway migration SQL.
 */
object HoneypotConfigs : IdTable<Long>("table_honeypot_config") {
    override val id = long("pk_hpc_id").entityId().autoIncrement()

    val guildId       = long("hpc_guild_id")
    val channelId     = long("hpc_channel_id")
    // Changed from integer to bool: the column is boolean in V0.3.0.0, PostgreSQL rejected the insert.
    val enabled       = bool("hpc_enabled").default(false)
    val content       = text("hpc_content")
    val imageUrl      = varchar("hpc_image_url", 2048).nullable()
    val actionType    = integer("hpc_action_type")
    val roleId        = long("hpc_role_id").nullable()
    val timeoutMinutes = long("hpc_timeout_minutes").nullable()
    val reason        = varchar("hpc_reason", 512).nullable()
    // Added: comma-separated ids of the roles allowed to write in the channel (V0.3.4.0).
    val exemptRoleIds = text("hpc_exempt_role_ids").nullable()
    // Added: counter and DM, see V0.11.2.0.
    val hits          = long("hpc_hits").default(0)
    val messageId     = long("hpc_message_id").nullable()
    val notifyUser    = bool("hpc_notify_user").default(true)
    val inviteLink    = varchar("hpc_invite_link", 100).nullable()
    val createdAt     = long("hpc_created_at")
    val updatedAt     = long("hpc_updated_at")
}
