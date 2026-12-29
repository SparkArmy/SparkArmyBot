package de.sparkarmy.jda.listener

import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.annotations.Handler
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import net.dv8tion.jda.api.audit.ActionType
import net.dv8tion.jda.api.audit.AuditLogEntry
import net.dv8tion.jda.api.audit.AuditLogKey
import net.dv8tion.jda.api.events.guild.GuildAuditLogEntryCreateEvent
import java.time.Duration
import java.time.OffsetDateTime

private val logger = KotlinLogging.logger {}

/**
 * Records moderation actions performed manually (or by other bots) from Discord's audit log.
 */
@Handler
@BService
class AuditLogListener(
    private val moderationService: ModerationService,
    private val persistenceService: PersistenceService
) {

    /** One moderation log row derived from an audit log entry. */
    internal data class DerivedAction(
        val action: ModerationAction,
        val roleId: Long? = null,
        val durationMinutes: Long? = null
    )

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onAuditLogEntryCreate(event: GuildAuditLogEntryCreateEvent) {
        val entry = event.entry
        val guildId = event.guild.idLong

        // Changed: the entry's User object is not available for this event, only the id is.
        val executorUserId = entry.userIdLong.takeIf { it != 0L }
        // Added: our own actions are already handled (honeypot logs them, undo marks them reverted).
        if (executorUserId == event.jda.selfUser.idLong) return

        val actions = deriveActions(entry)
        if (actions.isEmpty()) return

        val targetUserId = entry.targetIdLong

        // Satisfy FK constraints before writing the moderation log row.
        persistenceService.ensureGuild(guildId)
        persistenceService.ensureUser(targetUserId)
        executorUserId?.let { persistenceService.ensureUser(it) }

        // Changed: the duplicate check without time window is gone, it only ever let the
        // first event per user and action type through.
        for (derived in actions) {
            moderationService.logAction(
                ModerationService.LogEntry(
                    guildId = guildId,
                    targetUserId = targetUserId,
                    executorUserId = executorUserId,
                    source = LogSource.AUDIT_LOG,
                    actionType = derived.action,
                    roleId = derived.roleId,
                    reason = entry.reason,
                    durationMinutes = derived.durationMinutes
                )
            )

            logger.info {
                "Audit-Log entry captured: ${derived.action} for target user $targetUserId " +
                        "by executor ${executorUserId ?: "unknown"} in guild $guildId"
            }
        }
    }

    companion object {
        /** Translates an audit log entry into the moderation actions it describes. */
        internal fun deriveActions(entry: AuditLogEntry): List<DerivedAction> = when (entry.type) {
            ActionType.BAN -> listOf(DerivedAction(ModerationAction.BAN))
            ActionType.UNBAN -> listOf(DerivedAction(ModerationAction.UNBAN))
            ActionType.KICK -> listOf(DerivedAction(ModerationAction.KICK))
            // Changed: added and removed roles are told apart and keep their id, which undo needs.
            ActionType.MEMBER_ROLE_UPDATE ->
                changedRoleIds(entry, AuditLogKey.MEMBER_ROLES_ADD)
                    .map { DerivedAction(ModerationAction.ROLE_ADD, roleId = it) } +
                    changedRoleIds(entry, AuditLogKey.MEMBER_ROLES_REMOVE)
                        .map { DerivedAction(ModerationAction.ROLE_REMOVE, roleId = it) }
            // Added: timeouts arrive as member updates and were not captured at all.
            ActionType.MEMBER_UPDATE -> listOfNotNull(deriveTimeout(entry))
            else -> emptyList()
        }

        // The value of "$add"/"$remove" is a list of partial role objects ({id, name}).
        private fun changedRoleIds(entry: AuditLogEntry, key: AuditLogKey): List<Long> =
            (entry.getChangeByKey(key)?.getNewValue<Any?>() as? List<*>)
                .orEmpty()
                .mapNotNull { (it as? Map<*, *>)?.get("id")?.toString()?.toLongOrNull() }

        // A removed timeout has no new value (or one in the past) and is not recorded.
        private fun deriveTimeout(entry: AuditLogEntry): DerivedAction? {
            val value = entry.getChangeByKey(AuditLogKey.MEMBER_TIME_OUT)?.getNewValue<Any?>() as? String
                ?: return null
            val until = OffsetDateTime.parse(value)
            if (!until.isAfter(OffsetDateTime.now())) return null

            // Rounded up, the entry is created slightly after the timeout was set.
            val seconds = Duration.between(entry.timeCreated, until).seconds
            return DerivedAction(ModerationAction.TIMEOUT, durationMinutes = (seconds + 59) / 60)
        }
    }
}
