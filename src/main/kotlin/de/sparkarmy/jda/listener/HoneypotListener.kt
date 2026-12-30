package de.sparkarmy.jda.listener

import de.sparkarmy.coroutines.RateLimitManager
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.HoneypotAction
import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.moderation.ModerationService
import de.sparkarmy.service.persistence.PersistenceService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.User
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.message.MessageReceivedEvent
import java.time.Duration
import java.util.concurrent.TimeUnit

private val logger = KotlinLogging.logger {}

private const val DEFAULT_TIMEOUT_MINUTES = 60L
// Changed: visible in Discord's audit log, so it uses the public name of the feature.
private const val DEFAULT_REASON = "Catch-Zone"

// Added: a ban also removes everything the member wrote on the server within this time.
private const val BAN_DELETION_HOURS = 1

/**
 * Watches honeypot channels and punishes members who write into them.
 */
// Changed: no @Handler, it is only for buttons, menus, autocomplete and modals and caused a warning.
@BService
class HoneypotListener(
    private val service: HoneypotService,
    private val moderationService: ModerationService,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    // Added: posts the announcement through the log channel's webhook.
    private val logMessageSender: LogMessageSender
) {

    // Changed: no listener timeout (negative value). Actions of one guild are queued, during a raid
    // the default of 10 seconds would cancel the waiting ones. JDA's REST calls time out themselves.
    @BEventListener(mode = RunMode.ASYNC, timeout = -1)
    suspend fun onMessageCreate(event: MessageReceivedEvent) {
        // Added: never react to DMs, webhooks, bots (including our own honeypot post) or system messages.
        if (!event.isFromGuild || event.isWebhookMessage) return
        val user = event.author
        if (user.isBot || user.isSystem || event.message.type.isSystem) return

        val guild = event.guild
        val channel = event.channel
        // Changed: served from the service's cache, which also checks GuildFeature.HONEYPOT.
        val config = service.findActive(guild.idLong, channel.idLong) ?: return

        val member = event.member ?: return
        // Added: owner, administrators and members above the bot are exempt.
        // Changed: members with one of the honeypot's team roles are exempt as well.
        if (isExempt(member, guild.selfMember, config.exemptRoleIds)) return

        // Added: Discord keeps the message on timeouts, kicks and role actions, so delete it here.
        deleteMessage(event.message, config)

        // Changed: act first and log only on success, a failed ban used to show up as executed.
        try {
            if (!execute(guild, member, user, config)) return
            // Changed: both messages do not name the user any more (GDPR). If it worked, the moderation log does.
            logger.info { "Honeypot action executed: ${config.action} in channel ${channel.idLong}" }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Honeypot action failed: ${config.action} in channel ${channel.idLong}: $e" }
            return
        }

        // Satisfy FK constraints before writing the moderation log row.
        persistenceService.ensureGuild(guild.idLong)
        persistenceService.ensureUser(user.idLong, user.name)

        val action = mapHoneypotToModerationAction(config.action)
        moderationService.logAction(
            ModerationService.LogEntry(
                guildId = guild.idLong,
                targetUserId = user.idLong,
                executorUserId = null,
                source = LogSource.HONEYPOT,
                actionType = action,
                roleId = config.roleId,
                reason = config.reason,
                durationMinutes = config.timeoutMinutes
            )
        )

        postToModerationChannel(guild, user, channel.idLong, config)
    }

    /**
     * Added: deletes the message which triggered the honeypot, unless nobody gets punished for it.
     * Best effort, a missing permission must not prevent the action. Not queued in
     * [RateLimitManager], so deletions cannot hold up the actions during a raid.
     */
    private suspend fun deleteMessage(message: Message, config: HoneypotService.ConfigDto) {
        if (config.action == HoneypotAction.LOG_ONLY || config.action == HoneypotAction.UNBAN) return
        try {
            message.delete().await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to delete honeypot message ${message.idLong} in channel ${config.channelId}: $e" }
        }
    }

    /**
     * Performs the configured action, serialized per guild, passing the reason to Discord.
     * Returns false if nothing could be done; Discord errors are thrown.
     */
    private suspend fun execute(
        guild: Guild,
        member: Member,
        user: User,
        config: HoneypotService.ConfigDto
    ): Boolean {
        val reason = config.reason?.takeIf { it.isNotBlank() } ?: DEFAULT_REASON

        when (config.action) {
            HoneypotAction.BAN -> RateLimitManager.enqueue(guild.idLong) {
                // Changed: the timeframe was 0, which kept all messages of the member.
                guild.ban(user, BAN_DELETION_HOURS, TimeUnit.HOURS).reason(reason).await()
            }
            HoneypotAction.TIMEOUT -> {
                val minutes = (config.timeoutMinutes ?: DEFAULT_TIMEOUT_MINUTES)
                    .coerceIn(1, HoneypotService.MAX_TIMEOUT_MINUTES)
                RateLimitManager.enqueue(guild.idLong) {
                    member.timeoutFor(Duration.ofMinutes(minutes)).reason(reason).await()
                }
            }
            HoneypotAction.KICK -> RateLimitManager.enqueue(guild.idLong) {
                guild.kick(member).reason(reason).await()
            }
            HoneypotAction.ROLE_ASSIGN,
            HoneypotAction.SPY_ROLE,
            HoneypotAction.UNDERCOVER_ROLE -> {
                // Changed: a deleted role is reported instead of being logged as executed.
                val role = config.roleId?.let { guild.getRoleById(it) } ?: run {
                    logger.warn { "Honeypot role ${config.roleId} of channel ${config.channelId} no longer exists in guild ${guild.idLong}" }
                    return false
                }
                RateLimitManager.enqueue(guild.idLong) {
                    guild.addRoleToMember(member, role).reason(reason).await()
                }
            }
            HoneypotAction.LOG_ONLY -> {}
            // Changed: no longer executed, only old rows can still contain it.
            HoneypotAction.UNBAN -> {
                logger.warn { "Ignoring unsupported honeypot action UNBAN in channel ${config.channelId}" }
                return false
            }
        }
        return true
    }

    /**
     * Added: announces a honeypot hit in the guild's MODERATION log channel.
     * Changed: falls back to the system channel and then the first usable text channel, it used
     * to give up silently without a MODERATION channel. The fallback is not persisted.
     * Changed: posted as a container by [LogMessageSender] in the background, which also tries the
     * next channel if sending fails. A raid must not have to wait for its announcements.
     * Best effort, a failure must not affect the action or its log entry.
     */
    private suspend fun postToModerationChannel(
        guild: Guild,
        user: User,
        channelId: Long,
        config: HoneypotService.ConfigDto
    ) {
        try {
            val channels = notificationChannels(guild)
            if (channels.isEmpty()) {
                logger.warn { "No usable channel to announce the honeypot hit in guild ${guild.idLong}" }
                return
            }
            logMessageSender.enqueue(
                channels,
                LogMessages.catchZoneHit(
                    userId = user.idLong,
                    channelId = channelId,
                    action = mapHoneypotToModerationAction(config.action),
                    roleId = config.roleId,
                    durationMinutes = config.timeoutMinutes,
                    reason = config.reason
                )
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to announce the honeypot hit in guild ${guild.idLong}: $e" }
        }
    }

    /**
     * Added: channels for the announcement in order of preference, only those the bot can write in.
     * Honeypot channels are no fallback, nobody is supposed to read them.
     */
    private suspend fun notificationChannels(guild: Guild): List<GuildMessageChannel> {
        val configured = loggingService.getLogChannel(guild.idLong, LogChannelType.MODERATION)
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
        val system = guild.systemChannel?.takeIf { isUsableFallback(guild, it) }
        val firstText = guild.textChannels.firstOrNull { isUsableFallback(guild, it) }
        return listOfNotNull(configured, system, firstText).distinctBy { it.idLong }
    }

    private suspend fun isUsableFallback(guild: Guild, channel: GuildMessageChannel): Boolean =
        channel.canTalk() && service.findActive(guild.idLong, channel.idLong) == null

    private fun mapHoneypotToModerationAction(action: HoneypotAction): ModerationAction = when (action) {
        HoneypotAction.BAN -> ModerationAction.BAN
        HoneypotAction.UNBAN -> ModerationAction.UNBAN
        HoneypotAction.TIMEOUT -> ModerationAction.TIMEOUT
        HoneypotAction.KICK -> ModerationAction.KICK
        HoneypotAction.ROLE_ASSIGN -> ModerationAction.ROLE_ADD
        HoneypotAction.SPY_ROLE -> ModerationAction.SPY_ROLE
        HoneypotAction.UNDERCOVER_ROLE -> ModerationAction.UNDERCOVER_ROLE
        HoneypotAction.LOG_ONLY -> ModerationAction.LOG_ONLY
    }

    companion object {
        /** True for members a honeypot must never punish. Changed: includes the configured team roles. */
        internal fun isExempt(member: Member, selfMember: Member, exemptRoleIds: Set<Long> = emptySet()): Boolean =
            member.isOwner ||
                member.hasPermission(Permission.ADMINISTRATOR) ||
                !selfMember.canInteract(member) ||
                (exemptRoleIds.isNotEmpty() && member.roles.any { it.idLong in exemptRoleIds })
    }
}
