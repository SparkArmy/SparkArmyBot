package de.sparkarmy.service.punishment

import de.sparkarmy.coroutines.RateLimitManager
import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LogMessages.PunishmentEvent
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.UserSnowflake
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.time.Duration
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

/**
 * Added: carries out punishments in Discord and lifts them again, including the DM to the user
 * and the message in the MODERATION log channel.
 */
@BService
class PunishmentExecutor(
    private val service: PunishmentService,
    private val moderationService: ModerationService,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) {

    /** Why a punishment was not carried out, with its localization key. */
    enum class Problem(val key: String) {
        TARGET_IS_BOT("punishment.target_is_bot"),
        TARGET_IS_SELF("punishment.target_is_self"),
        NOT_A_MEMBER("punishment.not_a_member"),
        HIERARCHY("punishment.hierarchy"),
        BOT_HIERARCHY("punishment.bot_hierarchy"),
        BOT_PERMISSION("punishment.bot_permission"),
        TIMEOUT_ADMIN("punishment.timeout_admin"),
        NO_MUTE_ROLE("punishment.no_mute_role"),
        ROLE_NOT_ASSIGNABLE("punishment.role_not_assignable"),
        FAILED("punishment.failed"),
        FORGIVE_SELF("punishment.forgive_self"),
        FORGIVE_FAILED("punishment.forgive_failed")
    }

    /** [problem] is null if it worked; only then the other values have a meaning. */
    data class Result(val problem: Problem?, val logId: Long = 0, val dmSent: Boolean = false)

    /** Everything needed for one punishment. [member] is null if the target is not on the server. */
    class Order(
        val guild: Guild,
        val moderator: Member,
        val target: User,
        val member: Member?,
        val action: ModerationAction,
        val reason: String,
        val durationMinutes: Long?,
        val channelId: Long
    )

    /**
     * Checks and carries out [order]. [appealButton] creates the button for the DM from the id of
     * the punishment; it is only used if an appeal channel is set, and never for bans.
     */
    suspend fun punish(order: Order, appealButton: suspend (Long) -> ActionRowChildComponent): Result {
        val guild = order.guild
        val config = service.getConfig(guild.idLong)
        val role = when (order.action) {
            ModerationAction.WARN -> config.warnRoleId
            ModerationAction.MUTE -> config.muteRoleId
            else -> null
        }?.let { guild.getRoleById(it) }

        // Everything that can be known beforehand, so nobody gets a DM about a punishment that fails.
        check(order, role)?.let { return Result(it) }

        persistenceService.ensureGuild(guild.idLong)
        persistenceService.ensureUser(order.target.idLong, order.target.name)
        persistenceService.ensureUser(order.moderator.idLong, order.moderator.user.name)

        // Saved first, the appeal button in the DM needs the id.
        val row = service.create(
            PunishmentService.NewPunishment(
                guildId = guild.idLong,
                targetUserId = order.target.idLong,
                moderatorId = order.moderator.idLong,
                action = order.action,
                reason = order.reason,
                durationMinutes = order.durationMinutes,
                roleId = role?.idLong,
                channelId = order.channelId
            )
        )
        val id = row.id.value
        // Whoever is removed from the server cannot be reached afterwards.
        val removes = order.action == ModerationAction.KICK || order.action in PunishmentService.BANS

        // Changed: Discord does not deliver clicks to the bot once there is no mutual server, so
        // these users get a link. The button remains for kicks without a link, it works again
        // after rejoining, but would never work while banned.
        suspend fun appeal(): ActionRowChildComponent? = when {
            removes && config.appealLink != null -> Button.link(config.appealLink, Texts.of(guild.idLong)["button.appeal"])
            order.action in PunishmentService.BANS || config.appealChannelId == null -> null
            else -> appealButton(id)
        }
        suspend fun dm() = sendDm(order, row, appeal())

        var dm = if (removes && order.member != null) dm() else null

        try {
            RateLimitManager.enqueue(guild.idLong) { apply(order, role) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Changed: no user ids in the console output (GDPR), also in the messages below.
            logger.warn { "Punishment ${order.action} failed in guild ${guild.idLong}: $e" }
            service.delete(id)
            dm?.let { deleteDm(it) }
            return Result(Problem.FAILED)
        }

        // Only now, otherwise a failed attempt would end the punishment in force.
        service.endActive(
            guild.idLong, order.target.idLong, PunishmentService.replacedBy(order.action), exceptId = id
        )
        if (!removes) dm = dm()

        postLog(guild, PunishmentEvent.ISSUED, row, order.moderator.idLong, order.reason)
        return Result(null, id, dm != null)
    }

    private fun check(order: Order, role: Role?): Problem? {
        val self = order.guild.selfMember
        val member = order.member
        return when {
            order.target.idLong == self.idLong -> Problem.TARGET_IS_BOT
            order.target.idLong == order.moderator.idLong -> Problem.TARGET_IS_SELF
            member == null && order.action !in PunishmentService.BANS -> Problem.NOT_A_MEMBER
            member != null && (member.isOwner || !order.moderator.canInteract(member)) -> Problem.HIERARCHY
            member != null && !self.canInteract(member) -> Problem.BOT_HIERARCHY
            order.action == ModerationAction.MUTE && role == null -> Problem.NO_MUTE_ROLE
            // Discord does not allow timeouts for administrators.
            order.action == ModerationAction.TIMEOUT && member?.hasPermission(Permission.ADMINISTRATOR) == true ->
                Problem.TIMEOUT_ADMIN
            botPermission(order.action, role)?.let { !self.hasPermission(it) } == true -> Problem.BOT_PERMISSION
            role != null && !self.canInteract(role) -> Problem.ROLE_NOT_ASSIGNABLE
            else -> null
        }
    }

    private fun botPermission(action: ModerationAction, role: Role?): Permission? = when {
        role != null -> Permission.MANAGE_ROLES
        action == ModerationAction.WARN -> null
        else -> requiredPermission(action)
    }

    private suspend fun apply(order: Order, role: Role?) {
        val guild = order.guild
        val target = UserSnowflake.fromId(order.target.idLong)
        // Discord shows the bot as the executor, so the moderator is named in the reason.
        val reason = "[${order.moderator.user.name}] ${order.reason}".take(MAX_REASON_LENGTH)

        when (order.action) {
            ModerationAction.WARN, ModerationAction.MUTE ->
                role?.let { guild.addRoleToMember(target, it).reason(reason).await() }
            ModerationAction.TIMEOUT ->
                order.member!!.timeoutFor(Duration.ofMinutes(order.durationMinutes!!)).reason(reason).await()
            ModerationAction.KICK -> guild.kick(target).reason(reason).await()
            ModerationAction.BAN, ModerationAction.TEMPBAN ->
                guild.ban(target, 0, TimeUnit.SECONDS).reason(reason).await()
            else -> error("${order.action} is no punishment")
        }
    }

    /** Returns null if the user cannot get DMs, which is no reason not to punish them. */
    private suspend fun sendDm(order: Order, row: ModerationLogEntity, button: ActionRowChildComponent?): Message? = try {
        val message = LogMessages.of(order.guild.idLong).punishmentDm(
            guildName = order.guild.name,
            punishmentId = row.id.value,
            action = order.action,
            executedAt = row.executedAt,
            durationMinutes = order.durationMinutes,
            expiresAt = row.expiresAt,
            reason = order.reason,
            appealButton = button
        )
        order.target.openPrivateChannel().await().sendMessage(message).await()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        logger.info { "The user cannot be told about punishment ${row.id.value} by DM: $e" }
        null
    }

    private suspend fun deleteDm(message: Message) {
        try {
            message.delete().await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to delete the DM about a failed punishment: $e" }
        }
    }

    /**
     * Takes back the action of [row], whether it was a command, the catch zone or done by hand.
     * Returns null if it worked.
     */
    suspend fun forgive(guild: Guild, moderator: Member, row: ModerationLogEntity, reason: String?): Problem? {
        val moderatorId = moderator.idLong
        try {
            checkForgive(guild, moderator, row)?.let { return it }
            val auditReason = "[${moderator.user.name}] ${reason ?: "Forgiven"}".take(MAX_REASON_LENGTH)
            if (!lift(guild, row, auditReason)) return Problem.FORGIVE_FAILED
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to lift punishment ${row.id.value} in guild ${guild.idLong}: $e" }
            return Problem.FORGIVE_FAILED
        }
        moderationService.markReverted(row.id.value, moderatorId, reason)
        postLog(guild, PunishmentEvent.FORGIVEN, row, moderatorId, reason)
        return null
    }

    /**
     * Without these checks moderators could lift their own punishments, or get back roles which
     * were taken from them, as removed roles are assigned again.
     */
    private suspend fun checkForgive(guild: Guild, moderator: Member, row: ModerationLogEntity): Problem? {
        if (row.targetUserId == moderator.idLong && !moderator.isOwner) return Problem.FORGIVE_SELF
        val role = row.roleId?.let { guild.getRoleById(it) }
        // Warn and mute roles are assigned by the bot, moderators need not be above them.
        val byBot = moderationService.ordinalToAction(row.logActionType) in STICKY
        if (role != null && !byBot && !moderator.canInteract(role)) return Problem.HIERARCHY
        val member = findMember(guild, UserSnowflake.fromId(row.targetUserId))
        return if (member != null && member != moderator && !moderator.canInteract(member)) Problem.HIERARCHY else null
    }

    /** Deletes the entry of [row]. Returns false if the punishment is not over yet. */
    suspend fun delete(guild: Guild, moderatorId: Long, row: ModerationLogEntity, reason: String?): Boolean {
        // Without its entry, e.g. a temporary ban would never end.
        if (PunishmentService.isUnfinished(row)) return false
        service.delete(row.id.value)
        postLog(guild, PunishmentEvent.DELETED, row, moderatorId, reason)
        return true
    }

    /** Ends a temporary punishment whose time is up. Discord errors are thrown, to try again later. */
    suspend fun expire(guild: Guild, row: ModerationLogEntity) {
        val action = moderationService.ordinalToAction(row.logActionType)
        // Discord ends timeouts itself.
        if (action != ModerationAction.TIMEOUT) lift(guild, row, "Expired")
        service.markEnded(row.id.value)
        if (action == ModerationAction.TIMEOUT) return

        postLog(guild, PunishmentEvent.EXPIRED, row, null, row.reason)
        if (action == ModerationAction.TEMPBAN) warnAfterTempban(guild, row)
    }

    /**
     * A user coming back after a temporary ban gets the warn role. Stored as a regular warning, so
     * the role is assigned on joining like for any other one, and can be forgiven.
     */
    private suspend fun warnAfterTempban(guild: Guild, row: ModerationLogEntity) {
        val roleId = service.getConfig(guild.idLong).warnRoleId ?: return
        val warning = service.create(
            PunishmentService.NewPunishment(
                guildId = guild.idLong,
                targetUserId = row.targetUserId,
                moderatorId = null,
                action = ModerationAction.WARN,
                reason = Texts.of(guild.idLong)["punishment.after_tempban", "id" to row.id.value],
                roleId = roleId
            )
        )
        postLog(guild, PunishmentEvent.ISSUED, warning, null, warning.reason)
    }

    private suspend fun lift(guild: Guild, row: ModerationLogEntity, reason: String): Boolean {
        // Already over: the user may have been punished again since, that must stay in force.
        if (row.endedAt != null) return true

        val target = UserSnowflake.fromId(row.targetUserId)
        return when (moderationService.ordinalToAction(row.logActionType)) {
            ModerationAction.BAN, ModerationAction.TEMPBAN -> {
                try {
                    guild.unban(target).reason(reason).await()
                } catch (e: ErrorResponseException) {
                    // Somebody else was faster.
                    if (e.errorResponse != ErrorResponse.UNKNOWN_BAN) throw e
                }
                true
            }
            ModerationAction.TIMEOUT -> {
                if (!PunishmentService.isActive(row)) return true
                // Discord keeps the timeout of members who left, and it cannot be removed then.
                val member = findMember(guild, target) ?: return false
                member.removeTimeout().reason(reason).await()
                true
            }
            // Cannot be undone, only marked as such.
            // Changed: neither can a softban, the user is already unbanned.
            ModerationAction.KICK, ModerationAction.SOFTBAN -> true
            ModerationAction.WARN -> {
                val others = service.findActive(guild.idLong, row.targetUserId, setOf(ModerationAction.WARN))
                // The role stays as long as there is another warning.
                if (others.any { it.id.value != row.id.value }) true else removeRole(guild, target, row, reason)
            }
            ModerationAction.MUTE,
            ModerationAction.ROLE_ADD,
            ModerationAction.HONEYPOT_ROLE,
            ModerationAction.SPY_ROLE,
            ModerationAction.UNDERCOVER_ROLE -> removeRole(guild, target, row, reason)
            ModerationAction.ROLE_REMOVE -> {
                val role = row.roleId?.let { guild.getRoleById(it) } ?: return false
                val member = findMember(guild, target) ?: return false
                guild.addRoleToMember(member, role).reason(reason).await()
                true
            }
            // Changed: like an unban, a removed timeout is no punishment to take back.
            ModerationAction.UNBAN, ModerationAction.TIMEOUT_REMOVE, ModerationAction.LOG_ONLY -> false
        }
    }

    /** A deleted role or a member who left needs no removal. */
    private suspend fun removeRole(
        guild: Guild,
        target: UserSnowflake,
        row: ModerationLogEntity,
        reason: String
    ): Boolean {
        val role = row.roleId?.let { guild.getRoleById(it) } ?: return true
        val member = findMember(guild, target) ?: return true
        guild.removeRoleFromMember(member, role).reason(reason).await()
        return true
    }

    private suspend fun findMember(guild: Guild, target: UserSnowflake): Member? = try {
        guild.retrieveMember(target).await()
    } catch (e: ErrorResponseException) {
        if (e.errorResponse == ErrorResponse.UNKNOWN_MEMBER || e.errorResponse == ErrorResponse.UNKNOWN_USER) null
        else throw e
    }

    /** Gives a member who joined the roles of their punishments still in force. */
    suspend fun restoreRoles(guild: Guild, userId: Long) {
        val roles = service.findActive(guild.idLong, userId, STICKY)
            .mapNotNull { it.roleId }.distinct()
            .mapNotNull { guild.getRoleById(it) }
        for (role in roles) {
            try {
                RateLimitManager.enqueue(guild.idLong) {
                    guild.addRoleToMember(UserSnowflake.fromId(userId), role).reason("Punishment still in force").await()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to restore role ${role.idLong} of a returning member in guild ${guild.idLong}: $e" }
            }
        }
    }

    /** Posts the appeal to the appeal channel only, as it is not meant for everyone. */
    suspend fun postAppeal(guild: Guild, row: ModerationLogEntity, text: String): Boolean {
        val channel = service.getConfig(guild.idLong).appealChannelId
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return false
        val message = LogMessages.of(guild.idLong).appeal(
            punishmentId = row.id.value,
            userId = row.targetUserId,
            action = moderationService.ordinalToAction(row.logActionType),
            executedAt = row.executedAt,
            reason = row.reason,
            text = text
        )
        return logMessageSender.send(listOf(channel), message) != null
    }

    /** There is no fallback channel, punishments must not show up in public. */
    private suspend fun postLog(
        guild: Guild,
        event: PunishmentEvent,
        row: ModerationLogEntity,
        moderatorId: Long?,
        reason: String?
    ) {
        try {
            val channel = loggingService.getLogChannel(guild.idLong, LogChannelType.MODERATION)
                ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
                ?.takeIf { it.canTalk() }
                ?: return
            logMessageSender.enqueue(listOf(channel), logMessage(event, row, moderatorId, reason))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to announce punishment ${row.id.value} in guild ${guild.idLong}: $e" }
        }
    }

    private fun logMessage(
        event: PunishmentEvent,
        row: ModerationLogEntity,
        moderatorId: Long?,
        reason: String?
    ): MessageCreateData = LogMessages.of(row.guildId).punishment(
        event = event,
        punishmentId = row.id.value,
        action = moderationService.ordinalToAction(row.logActionType),
        targetUserId = row.targetUserId,
        moderatorId = moderatorId,
        durationMinutes = row.durationMinutes,
        channelId = row.channelId,
        reason = reason
    )

    companion object {
        /** Limit of Discord's audit log. */
        const val MAX_REASON_LENGTH = 512

        /** Discord's limit of 28 days. */
        const val MAX_TIMEOUT_MINUTES = 28L * 24 * 60

        private val STICKY = setOf(ModerationAction.WARN, ModerationAction.MUTE)

        /** Discord permission a moderator needs to issue or forgive [action]. */
        fun requiredPermission(action: ModerationAction): Permission = when (action) {
            // Added: SOFTBAN.
            ModerationAction.BAN, ModerationAction.TEMPBAN, ModerationAction.SOFTBAN,
            ModerationAction.UNBAN -> Permission.BAN_MEMBERS
            ModerationAction.KICK -> Permission.KICK_MEMBERS
            ModerationAction.ROLE_ADD, ModerationAction.ROLE_REMOVE, ModerationAction.HONEYPOT_ROLE,
            ModerationAction.SPY_ROLE, ModerationAction.UNDERCOVER_ROLE -> Permission.MANAGE_ROLES
            ModerationAction.WARN, ModerationAction.MUTE, ModerationAction.TIMEOUT,
            // Added: TIMEOUT_REMOVE.
            ModerationAction.TIMEOUT_REMOVE, ModerationAction.LOG_ONLY -> Permission.MODERATE_MEMBERS
        }
    }
}
