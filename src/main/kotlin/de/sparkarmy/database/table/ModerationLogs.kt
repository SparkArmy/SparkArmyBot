package de.sparkarmy.database.table

import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.IdTable

/**
 * Table: table_moderation_log
 *
 * Central audit log for all moderation actions performed against users.
 *
 * NO relationship to table_member. References table_user directly.
 *
 * Column storage (Exposed 1.6.1 compatible):
 * - ml_source: INTEGER storing LogSource ordinal.
 * - ml_action_type: INTEGER storing ModerationAction ordinal.
 * - ml_executed_at / ml_reverted_at: BIGINT storing epoch milliseconds.
 */
object ModerationLogs : IdTable<Long>("table_moderation_log") {
    override val id = long("pk_ml_id").entityId().autoIncrement()

    val guildId         = long("ml_guild_id")
    val targetUserId    = long("ml_target_user_id")
    val executorUserId  = long("ml_executor_user_id").nullable()
    val logSource       = integer("ml_source").default(0)
    val logActionType   = integer("ml_action_type")
    val roleId          = long("ml_role_id").nullable()
    val reason          = varchar("ml_reason", 1024).nullable()
    val durationMinutes = long("ml_duration_minutes").nullable()
    val executedAt      = long("ml_executed_at")
    val revertedBy      = long("ml_reverted_by").nullable()
    val revertedAt      = long("ml_reverted_at").nullable()
    val revertReason    = varchar("ml_revert_reason", 512).nullable()
    // Added: punishments, see V0.4.0.0.
    val expiresAt       = long("ml_expires_at").nullable()
    val endedAt         = long("ml_ended_at").nullable()
    val channelId       = long("ml_channel_id").nullable()
    val appealedAt      = long("ml_appealed_at").nullable()
}
