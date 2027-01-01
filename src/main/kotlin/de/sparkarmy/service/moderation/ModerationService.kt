package de.sparkarmy.service.moderation

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.database.entity.User
import de.sparkarmy.database.table.ModerationLogs
import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.eq
import java.time.Instant

@BService
class ModerationService(private val dbContext: DBContext) {

    data class LogEntry(
        val guildId: Long,
        val targetUserId: Long,
        val executorUserId: Long?,
        val source: LogSource,
        val actionType: ModerationAction,
        val roleId: Long?,
        val reason: String?,
        val durationMinutes: Long?,
        // Added: where it happened, shown when the action is taken back.
        val channelId: Long? = null
    )

    suspend fun logAction(entry: LogEntry) = dbContext.doTransaction {
        ModerationLogEntity.new {
            this.guildId = entry.guildId
            this.targetUserId = entry.targetUserId
            this.executorUserId = entry.executorUserId
            this.logSource = entry.source.ordinal
            this.logActionType = entry.actionType.ordinal
            this.roleId = entry.roleId
            this.reason = entry.reason
            this.durationMinutes = entry.durationMinutes
            this.channelId = entry.channelId
            this.executedAt = Instant.now().toEpochMilli()
        }
    }

    /**
     * Finds a non-reverted log by id and guild.
     */
    suspend fun findNotRevertedById(logId: Long, guildId: Long) = dbContext.doTransaction {
        ModerationLogEntity.findById(logId)?.let { row ->
            if (row.guildId == guildId && row.revertedAt == null) row else null
        }
    }

    /**
     * Marks a single log as reverted, matched by id (not the first non-reverted row globally).
     */
    suspend fun markReverted(logId: Long, revertedBy: Long?, reason: String?) = dbContext.doTransaction {
        ModerationLogEntity.findById(logId)?.let { row ->
            if (row.revertedAt == null) {
                // Added: ml_reverted_by references table_user, the admin may not have a row yet.
                if (revertedBy != null && User.findById(revertedBy) == null) {
                    User.new(revertedBy) { username = "Unknown User" }.flush()
                }
                row.revertedBy = revertedBy
                row.revertedAt = Instant.now().toEpochMilli()
                row.revertReason = reason
            }
        }
    }

    fun ordinalToAction(ordinal: Int): ModerationAction = ModerationAction.values()
        .firstOrNull { it.ordinal == ordinal } ?: ModerationAction.LOG_ONLY

    fun ordinalToSource(ordinal: Int): LogSource = LogSource.values()
        .firstOrNull { it.ordinal == ordinal } ?: LogSource.COMMAND

    suspend fun listLogs(
        guildId: Long,
        limit: Int,
        includeReverted: Boolean
    ): List<ModerationLogEntity> = dbContext.doTransaction {
        ModerationLogEntity.find { ModerationLogs.guildId eq guildId }
            .toList()
            .filter { includeReverted || it.revertedAt == null }
            .sortedByDescending { it.executedAt }
            .take(limit.coerceIn(1, 50))
    }
}
