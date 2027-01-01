package de.sparkarmy.jda.listener

import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.Scheduler
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.feature.FeatureService
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.punishment.PunishmentService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.audit.ActionType
import net.dv8tion.jda.api.audit.AuditLogEntry
import net.dv8tion.jda.api.audit.AuditLogKey
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.guild.GuildAuditLogEntryCreateEvent
import java.time.Duration
import java.time.OffsetDateTime

private val logger = KotlinLogging.logger {}

/**
 * Records moderation actions performed manually (or by other bots) from Discord's audit log
 * and posts them to the guild's MODERATION log channel.
 */
// Changed: no @Handler, it is only for buttons, menus, autocomplete and modals and caused a warning.
@BService
class AuditLogListener(
    private val moderationService: ModerationService,
    private val persistenceService: PersistenceService,
    // Added: both are needed to post the actions to the MODERATION log channel.
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender,
    // Added: punishments end if somebody lifts them by hand.
    private val punishmentService: PunishmentService,
    // Added: decides whether the actions are saved.
    private val featureService: FeatureService
) {

    // Added: whether an executor is a bot. Saves a request per role change of a busy bot.
    // Changed: user ids are personal data, so they are deleted after a day.
    private val botExecutors = Caffeine.newBuilder()
        .maximumSize(1000)
        .expireAfterWrite(Duration.ofDays(1))
        .scheduler(Scheduler.systemScheduler())
        .build<Long, Boolean>()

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
        // Added: before anything is saved, so a new manual ban is not ended right away.
        endPunishments(guildId, entry, actions)
        if (actions.isEmpty()) return

        val targetUserId = entry.targetIdLong

        // Added: only saved for the features which show or use the actions. They were saved on every
        // server before, although nobody had asked for it there.
        if (featureService.isAnyActive(guildId, STORING_FEATURES)) {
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

                // Changed: debug instead of info, one line per action floods the console. Without the
                // users, their ids are personal data and the console output is not encrypted.
                logger.debug { "Audit-Log entry captured: ${derived.action} in guild $guildId" }
            }
        }

        // Added: after saving, so a failed announcement cannot cost a log entry.
        postToModerationChannel(event, executorUserId, targetUserId, actions)
    }

    /**
     * Added: posts one message per audit log entry to the MODERATION log channel.
     *
     * Unlike honeypot hits there is no fallback channel: without a configured one, every manual
     * action would show up in a public channel. Role changes made by bots are left out, as
     * e.g. level roles would flood the channel.
     */
    private suspend fun postToModerationChannel(
        event: GuildAuditLogEntryCreateEvent,
        executorUserId: Long?,
        targetUserId: Long,
        actions: List<DerivedAction>
    ) {
        try {
            val guild = event.guild
            val channel = loggingService.getLogChannel(guild.idLong, LogChannelType.MODERATION)
                ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
                ?.takeIf { it.canTalk() }
                ?: return

            val isRoleChange = event.entry.type == ActionType.MEMBER_ROLE_UPDATE
            // Without an executor Discord changed the roles itself, that is no manual action either.
            if (isRoleChange && (executorUserId == null || isBot(event.jda, executorUserId))) return

            logMessageSender.enqueue(
                listOf(channel),
                LogMessages.of(guild.idLong).moderationAction(
                    action = if (isRoleChange) null else actions.first().action,
                    targetUserId = targetUserId,
                    executorUserId = executorUserId,
                    addedRoleIds = roleIds(actions, ModerationAction.ROLE_ADD),
                    removedRoleIds = roleIds(actions, ModerationAction.ROLE_REMOVE),
                    durationMinutes = actions.first().durationMinutes,
                    reason = event.entry.reason,
                    executedAt = event.entry.timeCreated
                )
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to announce an audit log entry in guild ${event.guild.idLong}: $e" }
        }
    }

    /**
     * Added: ends stored punishments which were lifted or replaced by hand. Uses the audit log, as
     * JDA's member events are only fired for cached members.
     */
    private suspend fun endPunishments(guildId: Long, entry: AuditLogEntry, actions: List<DerivedAction>) {
        val userId = entry.targetIdLong
        for (derived in actions) {
            when (derived.action) {
                ModerationAction.BAN, ModerationAction.UNBAN ->
                    punishmentService.endActive(guildId, userId, PunishmentService.BANS)
                // Changed: removing a timeout is an action of its own now.
                ModerationAction.TIMEOUT, ModerationAction.TIMEOUT_REMOVE ->
                    punishmentService.endActive(guildId, userId, PunishmentService.TIMEOUTS)
                // Changed: also ends the warnings of a removed warn role, like a mute. The role came
                // back when the member rejoined. The entries stay in the moderation log.
                ModerationAction.ROLE_REMOVE -> punishmentService.endActive(
                    guildId, userId, PunishmentService.MUTES + PunishmentService.WARNS, roleId = derived.roleId
                )
                else -> {}
            }
        }
    }

    private fun roleIds(actions: List<DerivedAction>, action: ModerationAction): List<Long> =
        actions.filter { it.action == action }.mapNotNull { it.roleId }

    /** Added: an executor who cannot be looked up counts as human, better one message too many. */
    private suspend fun isBot(jda: JDA, userId: Long): Boolean {
        botExecutors.getIfPresent(userId)?.let { return it }
        return try {
            jda.retrieveUserById(userId).await().isBot.also { botExecutors.put(userId, it) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Changed: without the user id, see above.
            logger.warn { "Failed to look up an audit log executor: $e" }
            false
        }
    }

    companion object {
        /** Added: /moderation-log lists the actions, /punishment forgive takes them back. */
        private val STORING_FEATURES = setOf(GuildFeature.MODERATION_LOG, GuildFeature.PUNISHMENT)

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

        // Changed: a removed timeout has no new value (or one in the past). It used to be left out,
        // so nobody could see in the log that a timeout was lifted by hand.
        private fun deriveTimeout(entry: AuditLogEntry): DerivedAction? {
            val change = entry.getChangeByKey(AuditLogKey.MEMBER_TIME_OUT) ?: return null
            val until = (change.getNewValue<Any?>() as? String)?.let(OffsetDateTime::parse)
            if (until == null || !until.isAfter(OffsetDateTime.now())) return DerivedAction(ModerationAction.TIMEOUT_REMOVE)

            // Rounded up, the entry is created slightly after the timeout was set.
            val seconds = Duration.between(entry.timeCreated, until).seconds
            return DerivedAction(ModerationAction.TIMEOUT, durationMinutes = (seconds + 59) / 60)
        }
    }
}
