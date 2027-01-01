package de.sparkarmy.service.ticket

import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LogMessages.TicketEvent
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.ticket.TicketService.MultiPanel
import de.sparkarmy.service.ticket.TicketService.Panel
import de.sparkarmy.service.ticket.TicketService.Ticket
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.asDeferred
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.TimeUtil
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/** Added: opens, changes and closes tickets in Discord, and posts to the TICKET log channel. */
@BService
class TicketManager(
    private val service: TicketService,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) {

    /** Why something was not possible, with its localization key. */
    enum class Problem(val key: String) {
        PANEL_CHANNEL_GONE("ticket.panel_channel_gone"),
        BOT_PERMISSIONS("ticket.bot_permissions"),
        ROLES_NOT_MENTIONABLE("ticket.roles_not_mentionable"),
        TEAM_CHANNEL("ticket.team_channel_unusable"),
        OPENER_CANNOT_WRITE("ticket.opener_cannot_write"),
        ALREADY_OPEN("ticket.already_open"),
        LIMIT_REACHED("ticket.limit_reached"),
        ROLE_NOT_ALLOWED("ticket.role_not_allowed"),
        OUTSIDE_HOURS("ticket.outside_hours"),
        NOT_TEAM("ticket.not_team"),
        TARGET_NOT_TEAM("ticket.target_not_team"),
        TARGET_CANNOT_SEE("ticket.target_cannot_see"),
        OPENER_UNKNOWN("ticket.opener_unknown"),
        CATEGORY_FULL("ticket.category_full"),
        CLOSED("ticket.is_closed"),
        NOT_CLOSED("ticket.is_not_closed"),
        ALREADY_CLAIMED("ticket.already_claimed"),
        NOT_CLAIMED("ticket.not_claimed"),
        CANNOT_REMOVE("ticket.cannot_remove"),
        CHANNEL_GONE("ticket.channel_gone"),
        FAILED("ticket.failed")
    }

    /**
     * [problem] is null if it worked. [channelId] is also set for [Problem.ALREADY_OPEN], and [opensAt]
     * (in seconds) for [Problem.OUTSIDE_HOURS].
     */
    data class OpenResult(val problem: Problem?, val channelId: Long? = null, val opensAt: Long? = null)

    /** Added: the message a ticket was opened from. [attachments] are links. */
    data class Source(val authorId: Long, val url: String, val content: String, val attachments: List<String>)

    /** Creates the buttons, which only work with the framework and therefore cannot be tested. */
    interface Buttons {
        suspend fun ticket(ticketId: Long, texts: Texts): List<ActionRowChildComponent>
        suspend fun join(ticketId: Long, texts: Texts): ActionRowChildComponent
        suspend fun rating(ticketId: Long): List<ActionRowChildComponent>
    }

    // Panel and user of tickets being opened, so clicking twice does not open two.
    private val opening = ConcurrentHashMap.newKeySet<Pair<Long, Long>>()

    /** Added: replaced in tests. */
    internal var now: () -> Instant = Instant::now

    /** Added: why [member] may not open tickets of [panel] right now, or null. */
    fun checkOpener(panel: Panel, member: Member): OpenResult? {
        val options = panel.options
        val roles = member.roles.map { it.idLong }
        if (roles.any { it in options.deniedRoleIds }) return OpenResult(Problem.ROLE_NOT_ALLOWED)
        if (options.allowedRoleIds.isNotEmpty() && roles.none { it in options.allowedRoleIds }) {
            return OpenResult(Problem.ROLE_NOT_ALLOWED)
        }
        val opensAt = if (options.blockOutsideHours) opensAt(panel) else null
        return opensAt?.let { OpenResult(Problem.OUTSIDE_HOURS, opensAt = it) }
    }

    /** Added: when the team is back in seconds, or null if it is there now. */
    private fun opensAt(panel: Panel): Long? {
        val hours = panel.options.hours ?: return null
        val time = now().atZone(ZoneId.of(panel.options.timezone))
        return if (hours.isOpen(time)) null else hours.nextOpening(time).toEpochSecond()
    }

    /** Checks if tickets of [panel] can be opened, to tell admins before they save it. */
    fun checkPanel(guild: Guild, panel: Panel): Problem? {
        val channel = guild.getTextChannelById(panel.channelId) ?: return Problem.PANEL_CHANNEL_GONE
        val self = guild.selfMember
        if (!self.hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND)) return Problem.BOT_PERMISSIONS

        if (panel.mode == TicketMode.CHANNEL) {
            val category = panel.categoryId?.let { guild.getCategoryById(it) } ?: channel.parentCategory
            // Discord wants them for the whole server: the new channel does not inherit from the category.
            val allowed = self.hasPermission(*CHANNEL_PERMISSIONS) &&
                (category == null || self.hasPermission(category, *CHANNEL_PERMISSIONS))
            return if (allowed) null else Problem.BOT_PERMISSIONS
        }

        if (!self.hasPermission(channel, *THREAD_PERMISSIONS)) return Problem.BOT_PERMISSIONS
        val roles = teamRoles(guild, panel.teamRoleIds)
        // Changed: team roles which do not see the channel are no problem here, see [rolesWithoutAccess].
        if (panel.teamChannelId != null) {
            val teamChannel = guild.getChannelById(GuildMessageChannel::class.java, panel.teamChannelId)
            return if (teamChannel?.canTalk() == true) null else Problem.TEAM_CHANNEL
        }
        // The ping is what adds the team to the thread.
        val canPing = self.hasPermission(channel, Permission.MESSAGE_MENTION_EVERYONE) || roles.all { it.isMentionable }
        return if (canPing) null else Problem.ROLES_NOT_MENTIONABLE
    }

    /**
     * Added: team roles which do not see the channel of [panel] by themselves. Discord only lets members
     * into a thread who see its channel, but they may do so through another role, so this is only a hint.
     */
    fun rolesWithoutAccess(guild: Guild, panel: Panel): List<Role> {
        if (panel.mode != TicketMode.THREAD) return emptyList()
        val channel = guild.getTextChannelById(panel.channelId) ?: return emptyList()
        return teamRoles(guild, panel.teamRoleIds).filterNot { it.hasPermission(channel, Permission.VIEW_CHANNEL) }
    }

    private fun teamRoles(guild: Guild, ids: Set<Long>): List<Role> = ids.mapNotNull { guild.getRoleById(it) }

    /**
     * Updates the message of [panel], or posts it if there is none (any more). Returns false if
     * that failed.
     *
     * Changed: a panel without a message stays that way while it is part of a multi panel.
     */
    suspend fun publishPanel(guild: Guild, panel: Panel, button: ActionRowChildComponent): Boolean {
        val channel = guild.getTextChannelById(panel.channelId) ?: return false
        val message = TicketMessages.panel(panel, button)
        return try {
            if (panel.messageId != null && editMessage(channel, panel.messageId, message)) return true
            if (service.listMultiPanels(guild.idLong).any { panel.id in it.panelIds }) {
                if (panel.messageId != null) service.savePanel(panel.copy(messageId = null))
            } else {
                val sent = channel.sendMessage(message).setAllowedMentions(emptyList<Message.MentionType>()).await()
                service.savePanel(panel.copy(messageId = sent.idLong))
            }
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to publish ticket panel ${panel.id} in guild ${guild.idLong}: $e" }
            false
        }
    }

    /**
     * Returns false if the message has to be posted again, because it was deleted.
     * Changed: also if it has components v2 and [message] has not, as Discord does not allow that change.
     */
    private suspend fun editMessage(channel: TextChannel, id: Long, message: MessageCreateData): Boolean = try {
        channel.editMessageById(id, MessageEditData.fromCreateData(message))
            .setAllowedMentions(emptyList<Message.MentionType>()).await()
        true
    } catch (e: ErrorResponseException) {
        if (e.errorResponse != ErrorResponse.UNKNOWN_MESSAGE && message.isUsingComponentsV2) throw e
        false
    }

    suspend fun deletePanel(guild: Guild, panel: Panel) {
        service.deletePanel(panel.id)
        panel.messageId?.let { deleteMessage(guild, panel.channelId, it) }
    }

    /** Changed: shared with multi panels. Returns false if the message still exists. */
    private suspend fun deleteMessage(guild: Guild, channelId: Long, messageId: Long): Boolean = try {
        guild.getTextChannelById(channelId)?.deleteMessageById(messageId)?.await()
        true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        logger.info { "Message of a ticket panel in channel $channelId could not be deleted: $e" }
        (e as? ErrorResponseException)?.errorResponse == ErrorResponse.UNKNOWN_MESSAGE
    }

    /** Added: removes only the message of [panel], because a multi panel offers it now. */
    suspend fun hidePanel(guild: Guild, panel: Panel) {
        val messageId = panel.messageId ?: return
        if (deleteMessage(guild, panel.channelId, messageId)) service.savePanel(panel.copy(messageId = null))
    }

    /** Added: like [publishPanel]. [rows] are the buttons or the select menu. */
    suspend fun publishMultiPanel(
        guild: Guild, multi: MultiPanel, panels: List<Panel>, rows: List<List<ActionRowChildComponent>>,
        besideButtons: List<Button> = emptyList()
    ): Boolean {
        val channel = guild.getTextChannelById(multi.channelId) ?: return false
        val message = TicketMessages.multiPanel(multi, panels, rows, besideButtons)
        return try {
            if (multi.messageId == null || !editMessage(channel, multi.messageId, message)) {
                val sent = channel.sendMessage(message).setAllowedMentions(emptyList<Message.MentionType>()).await()
                service.saveMultiPanel(multi.copy(messageId = sent.idLong))
                // Added: it still exists if only its kind could not be changed.
                if (multi.messageId != null) deleteMessage(guild, multi.channelId, multi.messageId)
            }
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to publish ticket multi panel ${multi.id} in guild ${guild.idLong}: $e" }
            false
        }
    }

    suspend fun deleteMultiPanel(guild: Guild, multi: MultiPanel) {
        service.deleteMultiPanel(multi.id)
        multi.messageId?.let { deleteMessage(guild, multi.channelId, it) }
    }

    /** [answers] are pairs of question and answer. */
    suspend fun open(
        guild: Guild,
        panel: Panel,
        opener: Member,
        answers: List<Pair<String, String>>,
        buttons: Buttons,
        source: Source? = null
    ): OpenResult {
        val key = panel.id to opener.idLong
        if (!opening.add(key)) return OpenResult(Problem.ALREADY_OPEN)
        try {
            // Tickets whose channel is gone or whose thread was archived for inactivity do not count.
            // Changed: the panel sets how many are allowed.
            val open = service.findOpen(panel.id, opener.idLong).filter { cachedChannel(guild, it) != null }
            if (open.size >= panel.options.maxOpen) {
                return if (open.size == 1) OpenResult(Problem.ALREADY_OPEN, open.single().channelId)
                else OpenResult(Problem.LIMIT_REACHED)
            }
            checkOpener(panel, opener)?.let { return it }

            // The permissions may have changed since the panel was set up.
            checkPanel(guild, panel)?.let { return OpenResult(it) }
            val panelChannel = guild.getTextChannelById(panel.channelId) ?: return OpenResult(Problem.PANEL_CHANNEL_GONE)
            if (panel.mode == TicketMode.THREAD &&
                !opener.hasPermission(panelChannel, Permission.MESSAGE_SEND_IN_THREADS)
            ) return OpenResult(Problem.OPENER_CANNOT_WRITE)

            if (panel.mode == TicketMode.CHANNEL) {
                val category = panel.categoryId?.let { guild.getCategoryById(it) } ?: panelChannel.parentCategory
                if (category != null && category.channels.size >= MAX_CATEGORY_CHANNELS) return OpenResult(Problem.CATEGORY_FULL)
            }

            persistenceService.ensureUser(opener.idLong, opener.user.name)
            // First, as its number is part of the name.
            val created = service.createTicket(panel, opener.idLong)
            var channel: GuildMessageChannel? = null
            val ticket = try {
                channel = createChannel(guild, panel, panelChannel, created, opener)
                service.setChannel(created.id, channel.idLong)
                created.copy(channelId = channel.idLong).also { greet(channel, panel, it, answers, buttons, source) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to open a ticket of panel ${panel.id} in guild ${guild.idLong}: $e" }
                service.deleteTicket(created.id)
                discard(channel)
                return OpenResult(Problem.FAILED)
            }

            if (ticket.mode == TicketMode.THREAD && panel.teamChannelId != null) notifyTeam(guild, panel.teamChannelId, ticket, buttons)
            postLog(guild, ticket, TicketEvent.OPENED, opener.idLong)
            return OpenResult(null, ticket.channelId)
        } finally {
            opening.remove(key)
        }
    }

    // Changed: the name can be set, but not with user names, so these do not stay in the channel list (GDPR).
    private suspend fun createChannel(
        guild: Guild, panel: Panel, panelChannel: TextChannel, ticket: Ticket, opener: Member
    ): GuildMessageChannel {
        val name = channelName(panel, ticket.id)
        if (panel.mode == TicketMode.THREAD) {
            val thread = panelChannel.createThreadChannel(name, true)
                // Only the bot adds people, through /ticket add.
                .setInvitable(false)
                .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_1_WEEK)
                .await()
            thread.addThreadMemberById(opener.idLong).await()
            return thread
        }

        val category = panel.categoryId?.let { guild.getCategoryById(it) } ?: panelChannel.parentCategory
        // Set explicitly instead of copying those of the category, which may let others in.
        var action = guild.createTextChannel(name)
            .addRolePermissionOverride(guild.idLong, emptyList(), listOf(Permission.VIEW_CHANNEL))
            .addMemberPermissionOverride(guild.selfMember.idLong, MEMBER_ACCESS, emptyList())
            .addMemberPermissionOverride(opener.idLong, MEMBER_ACCESS, emptyList())
        if (category != null) action = action.setParent(category)
        for (role in teamRoles(guild, panel.teamRoleIds)) {
            action = action.addRolePermissionOverride(role.idLong, MEMBER_ACCESS, emptyList())
        }
        return action.await()
    }

    private suspend fun greet(
        channel: GuildMessageChannel, panel: Panel, ticket: Ticket, answers: List<Pair<String, String>>, buttons: Buttons,
        source: Source?
    ) {
        val pingRoles = ticket.mode == TicketMode.CHANNEL || panel.teamChannelId == null
        val texts = Texts.of(ticket.guildId)
        val message = TicketMessages.opened(ticket, panel.welcome, pingRoles, buttons.ticket(ticket.id, texts), texts)
        channel.sendMessage(message)
            .setAllowedMentions(emptyList<Message.MentionType>())
            .mentionUsers(ticket.openerId!!)
            .mentionRoles(*(if (pingRoles) ticket.teamRoleIds else emptySet()).toLongArray())
            .await()
        if (source != null) say(channel, TicketMessages.source(source, texts))
        if (answers.isNotEmpty()) say(channel, TicketMessages.answers(answers))
        opensAt(panel)?.let { say(channel, TicketMessages.outsideHours(it, texts)) }
    }

    private suspend fun discard(channel: GuildMessageChannel?) {
        try {
            channel?.delete()?.await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to delete the unusable ticket channel ${channel?.idLong}: $e" }
        }
    }

    private suspend fun notifyTeam(guild: Guild, teamChannelId: Long, ticket: Ticket, buttons: Buttons) {
        try {
            val channel = guild.getChannelById(GuildMessageChannel::class.java, teamChannelId) ?: return
            say(channel, TicketMessages.teamNotice(ticket, buttons.join(ticket.id, Texts.of(guild.idLong)), Texts.of(guild.idLong)))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to tell the team about ticket ${ticket.id} in guild ${guild.idLong}: $e" }
        }
    }

    /** Adds a team member who clicked the button in the team channel. */
    suspend fun join(guild: Guild, ticket: Ticket, member: Member): Problem? = teamAction(ticket, member) {
        val thread = cachedChannel(guild, ticket) as? ThreadChannel ?: return Problem.CHANNEL_GONE
        thread.addThreadMemberById(member.idLong).await()
        null
    }

    suspend fun claim(guild: Guild, ticket: Ticket, member: Member): Problem? = teamAction(ticket, member) {
        persistenceService.ensureUser(member.idLong, member.user.name)
        if (!service.claim(ticket.id, member.idLong)) return Problem.ALREADY_CLAIMED
        handlerChanged(guild, ticket, member, Texts.of(guild.idLong)["ticket.claimed", "user" to "<@${member.idLong}>"])
        postLog(guild, ticket, TicketEvent.CLAIMED, member.idLong)
        null
    }

    /** Hands [ticket] over to [target], who has to be in the team as well. */
    suspend fun assign(guild: Guild, ticket: Ticket, member: Member, target: Member): Problem? = teamAction(ticket, member) {
        if (!isTeam(target, ticket)) return Problem.TARGET_NOT_TEAM
        persistenceService.ensureUser(target.idLong, target.user.name)
        service.setHandler(ticket.id, target.idLong)
        handlerChanged(guild, ticket, target, Texts.of(guild.idLong)[
            "ticket.assigned", "user" to "<@${member.idLong}>", "target" to "<@${target.idLong}>"
        ])
        postLog(guild, ticket, TicketEvent.ASSIGNED, member.idLong, target.idLong)
        null
    }

    suspend fun release(guild: Guild, ticket: Ticket, member: Member): Problem? = teamAction(ticket, member) {
        if (ticket.handlerId == null) return Problem.NOT_CLAIMED
        service.setHandler(ticket.id, null)
        handlerChanged(guild, ticket, null, Texts.of(guild.idLong)["ticket.released", "user" to "<@${member.idLong}>"])
        postLog(guild, ticket, TicketEvent.RELEASED, member.idLong)
        null
    }

    private suspend fun handlerChanged(guild: Guild, ticket: Ticket, handler: Member?, text: String) {
        val channel = cachedChannel(guild, ticket) ?: return
        when (channel) {
            is ThreadChannel -> if (handler != null) channel.addThreadMemberById(handler.idLong).await()
            is TextChannel -> {
                // The former one is a normal team member again, unless it is their own ticket.
                if (ticket.handlerId != null && ticket.handlerId != ticket.openerId && ticket.handlerId != handler?.idLong) {
                    channel.memberPermissionOverrides.firstOrNull { it.idLong == ticket.handlerId }?.delete()?.await()
                }
                if (handler != null) channel.upsertPermissionOverride(handler).grant(MEMBER_ACCESS).await()
                // Both were just changed, their cached permissions may be outdated.
                setAccess(channel, ticket.copy(handlerId = handler?.idLong), writable = true, skip = setOf(ticket.handlerId, handler?.idLong))
            }
        }
        say(channel, TicketMessages.notice(text))
    }

    /**
     * Who may write in a ticket channel: nobody if it is not [writable]. Otherwise everybody added
     * personally, and the team roles as long as nobody took over the ticket.
     */
    private suspend fun setAccess(channel: TextChannel, ticket: Ticket, writable: Boolean, skip: Set<Long?> = emptySet()) {
        val selfId = channel.guild.selfMember.idLong
        for (override in channel.permissionOverrides) {
            if (override.idLong == selfId || override.idLong == channel.guild.idLong || override.idLong in skip) continue
            val mayWrite = writable && (override.isMemberOverride || ticket.handlerId == null)
            val manager = override.manager
            (if (mayWrite) manager.grant(Permission.MESSAGE_SEND) else manager.deny(Permission.MESSAGE_SEND)).await()
        }
    }

    suspend fun addMember(guild: Guild, ticket: Ticket, member: Member, target: Member): Problem? = teamAction(ticket, member) {
        when (val channel = cachedChannel(guild, ticket) ?: return Problem.CHANNEL_GONE) {
            is ThreadChannel -> {
                val parent = guild.getTextChannelById(ticket.parentId)
                if (parent == null || !target.hasPermission(parent, Permission.VIEW_CHANNEL)) return Problem.TARGET_CANNOT_SEE
                channel.addThreadMemberById(target.idLong).await()
            }
            is TextChannel -> channel.upsertPermissionOverride(target).grant(MEMBER_ACCESS).await()
        }
        postLog(guild, ticket, TicketEvent.MEMBER_ADDED, member.idLong, target.idLong)
        null
    }

    suspend fun removeMember(guild: Guild, ticket: Ticket, member: Member, targetId: Long): Problem? = teamAction(ticket, member) {
        if (targetId == ticket.openerId || targetId == ticket.handlerId || targetId == guild.selfMember.idLong) {
            return Problem.CANNOT_REMOVE
        }
        when (val channel = cachedChannel(guild, ticket) ?: return Problem.CHANNEL_GONE) {
            is ThreadChannel -> channel.removeThreadMemberById(targetId).await()
            is TextChannel -> channel.memberPermissionOverrides.firstOrNull { it.idLong == targetId }?.delete()?.await()
        }
        postLog(guild, ticket, TicketEvent.MEMBER_REMOVED, member.idLong, targetId)
        null
    }

    /** Asks the opener if the ticket can be closed. */
    suspend fun requestClose(guild: Guild, ticket: Ticket, member: Member, buttons: List<ActionRowChildComponent>): Problem? =
        teamAction(ticket, member) {
            val openerId = ticket.openerId ?: return Problem.OPENER_UNKNOWN
            val channel = cachedChannel(guild, ticket) ?: return Problem.CHANNEL_GONE
            channel.sendMessage(TicketMessages.closeRequest(ticket, buttons, Texts.of(guild.idLong)))
                .setAllowedMentions(emptyList<Message.MentionType>())
                .mentionUsers(openerId)
                .await()
            null
        }

    /**
     * Closes [ticket]. Call [lock] afterwards: once the thread is archived, clicks in it cannot be
     * answered any more.
     *
     * Changed: only the team can close tickets. The opener can only agree if the team asked for it
     * with [requestClose], which is what [requested] stands for.
     */
    suspend fun close(guild: Guild, ticket: Ticket, member: Member, reason: String?, requested: Boolean = false): Problem? {
        val agreed = requested && member.idLong == ticket.openerId
        if (!agreed && !isTeam(member, ticket)) return Problem.NOT_TEAM
        persistenceService.ensureUser(member.idLong, member.user.name)
        if (!service.close(ticket.id, member.idLong, reason)) return Problem.CLOSED

        postLog(guild, ticket, TicketEvent.CLOSED, member.idLong, reason = reason)
        try {
            val texts = Texts.of(guild.idLong)
            val text = texts["ticket.closed", "user" to "<@${member.idLong}>"] + reason?.let { "\n**${texts["field.reason"]}:** $it" }.orEmpty()
            cachedChannel(guild, ticket)?.let { say(it, TicketMessages.notice(text)) }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to announce that ticket ${ticket.id} was closed: $e" }
        }
        return null
    }

    /** Added: closes and locks [ticket] without anybody asking for it. Returns false if it was closed already. */
    suspend fun closeAutomatically(guild: Guild, ticket: Ticket, reason: String): Boolean {
        if (!service.close(ticket.id, null, reason)) return false
        postLog(guild, ticket, TicketEvent.CLOSED, null, reason = reason)
        try {
            cachedChannel(guild, ticket)?.let {
                say(it, TicketMessages.notice(Texts.of(guild.idLong)["ticket.closed_automatically", "reason" to reason]))
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to announce that ticket ${ticket.id} was closed: $e" }
        }
        lock(guild, ticket)
        return true
    }

    /**
     * Added: warns the opener of a ticket who did not answer the team for the time set in [panel], and
     * closes it a day later. Returns true if it was closed. Discord errors are thrown.
     *
     * Nothing happens while the opener waits for the team, however long that takes.
     */
    suspend fun closeIfInactive(guild: Guild, ticket: Ticket, panel: Panel): Boolean {
        val openerId = ticket.openerId ?: return false
        val channel = cachedChannel(guild, ticket) ?: return false
        val latestId = channel.latestMessageIdLong
        if (latestId == 0L) return false
        val age = Duration.between(TimeUtil.getTimeCreated(latestId).toInstant(), now())

        // Any message after the warning starts all over again.
        if (ticket.warningMessageId == latestId) {
            return age >= WARNING_PERIOD && closeAutomatically(guild, ticket, Texts.of(guild.idLong)["ticket.reason_no_answer"])
        }
        val days = if (ticket.mode == TicketMode.THREAD) minOf(panel.options.closeAfterDays, MAX_THREAD_DAYS)
        else panel.options.closeAfterDays
        if (age < Duration.ofDays(days.toLong())) return false

        // Messages of the bot are no answer, e.g. that somebody took over the ticket.
        val lastAuthor = channel.history.retrievePast(MAX_HISTORY).await()
            .firstOrNull { !it.author.isBot && !it.isWebhookMessage && !it.type.isSystem }?.author?.idLong
        if (lastAuthor == null || lastAuthor == openerId) return false

        val warning = channel.sendMessage(TicketMessages.closeWarning(ticket, Texts.of(guild.idLong)))
            .setAllowedMentions(emptyList<Message.MentionType>())
            .mentionUsers(openerId)
            .await()
        service.setWarning(ticket.id, warning.idLong)
        return false
    }

    /** Added: asks the opener of a closed ticket for a rating by DM, if the panel wants that. */
    suspend fun askForRating(guild: Guild, ticket: Ticket, buttons: Buttons) {
        val openerId = ticket.openerId ?: return
        val panel = ticket.panelId?.let { service.findPanel(it, guild.idLong) } ?: return
        if (!panel.options.rating) return
        try {
            guild.jda.retrieveUserById(openerId).await().openPrivateChannel().await()
                .sendMessage(TicketMessages.ratingRequest(guild.name, ticket, buttons.rating(ticket.id), Texts.of(guild.idLong)))
                .await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.debug { "The opener of ticket ${ticket.id} cannot be asked for a rating: $e" }
        }
    }

    suspend fun postRating(guild: Guild, ticket: Ticket, stars: Int) =
        postLog(guild, ticket, TicketEvent.RATED, ticket.openerId, stars = stars)

    /** Locks a closed ticket, and archives it if it is a thread. Returns false if that failed. */
    suspend fun lock(guild: Guild, ticket: Ticket): Boolean = try {
        when (val channel = cachedChannel(guild, ticket)) {
            is ThreadChannel -> channel.manager.setLocked(true).setArchived(true).await()
            is TextChannel -> setAccess(channel, ticket, writable = false)
        }
        true
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        logger.warn { "Failed to lock ticket ${ticket.id} in guild ${guild.idLong}: $e" }
        false
    }

    suspend fun reopen(guild: Guild, ticket: Ticket, member: Member): Problem? {
        if (!isTeam(member, ticket)) return Problem.NOT_TEAM
        if (!ticket.closed) return Problem.NOT_CLOSED
        return attempt(ticket) {
            val channel = cachedChannel(guild, ticket) ?: archivedThread(guild, ticket) ?: return Problem.CHANNEL_GONE
            when (channel) {
                // One after the other: an archived thread accepts no other changes.
                is ThreadChannel -> {
                    channel.manager.setArchived(false).await()
                    channel.manager.setLocked(false).await()
                }
                is TextChannel -> setAccess(channel, ticket, writable = true)
            }
            service.reopen(ticket.id)
            say(channel, TicketMessages.notice(Texts.of(guild.idLong)["ticket.reopened", "user" to "<@${member.idLong}>"]))
            postLog(guild, ticket, TicketEvent.REOPENED, member.idLong)
            null
        }
    }

    private fun cachedChannel(guild: Guild, ticket: Ticket): GuildMessageChannel? =
        ticket.channelId?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }

    /** Archived threads are not cached, and can only be looked up through their channel. */
    private suspend fun archivedThread(guild: Guild, ticket: Ticket): ThreadChannel? {
        if (ticket.mode != TicketMode.THREAD) return null
        val parent = guild.getTextChannelById(ticket.parentId) ?: return null
        return parent.retrieveArchivedPrivateThreadChannels().takeAsync(MAX_ARCHIVED_THREADS).asDeferred().await()
            .firstOrNull { it.idLong == ticket.channelId }
    }

    /** For actions on open tickets reserved for the team. */
    private inline fun teamAction(ticket: Ticket, member: Member, block: () -> Problem?): Problem? {
        if (!isTeam(member, ticket)) return Problem.NOT_TEAM
        if (ticket.closed) return Problem.CLOSED
        return attempt(ticket, block)
    }

    private inline fun attempt(ticket: Ticket, block: () -> Problem?): Problem? = try {
        block()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        logger.warn { "Action on ticket ${ticket.id} in guild ${ticket.guildId} failed: $e" }
        Problem.FAILED
    }

    private suspend fun say(channel: GuildMessageChannel, message: MessageCreateData) {
        channel.sendMessage(message).setAllowedMentions(emptyList<Message.MentionType>()).await()
    }

    private suspend fun postLog(
        guild: Guild, ticket: Ticket, event: TicketEvent, userId: Long?, targetId: Long? = null, reason: String? = null,
        stars: Int? = null
    ) = postLog(
        guild,
        LogMessages.of(guild.idLong).ticket(event, ticket.id, ticket.panelTitle, ticket.channelId, ticket.openerId, userId, targetId, reason, stars)
    )

    /** There is no fallback channel, tickets must not show up in public. */
    suspend fun postLog(guild: Guild, message: MessageCreateData) {
        try {
            val channel = loggingService.getLogChannel(guild.idLong, LogChannelType.TICKET)
                ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
                ?.takeIf { it.canTalk() }
                ?: return
            logMessageSender.enqueue(listOf(channel), message)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to post to the ticket log of guild ${guild.idLong}: $e" }
        }
    }

    companion object {
        /** Discord returns 100 per request, newest first. */
        private const val MAX_ARCHIVED_THREADS = 1000

        /** Added: Discord archives threads after 7 days, and the warning has to come before that. */
        const val MAX_THREAD_DAYS = 6

        const val DEFAULT_NAME_SCHEME = "ticket-{number}"
        private const val MAX_NAME_LENGTH = 100

        /** Added: fills in the scheme of [panel]. Long titles are shortened, so the number is never cut off. */
        internal fun channelName(panel: Panel, ticketId: Long): String {
            val scheme = panel.options.nameScheme ?: DEFAULT_NAME_SCHEME
            val length = scheme.replace("{number}", "$ticketId").replace("{panel}", "").length
            val count = scheme.split("{panel}").size - 1
            val title = if (count == 0) "" else panel.title.take(((MAX_NAME_LENGTH - length) / count).coerceAtLeast(0)).trim()
            // The title last, as it could contain a placeholder itself.
            return scheme.replace("{number}", "$ticketId").replace("{panel}", title).take(MAX_NAME_LENGTH)
        }

        /** Added: with the number, as /ticket reopen needs it. */
        fun isNameScheme(text: String): Boolean = "{number}" in text && text.length <= MAX_NAME_LENGTH - NUMBER_LENGTH &&
            '{' !in text.replace("{number}", "").replace("{panel}", "")

        /** How much longer a number can be than its placeholder. */
        private const val NUMBER_LENGTH = 11

        /** Added: time to answer after the warning. */
        private val WARNING_PERIOD = Duration.ofDays(1)
        private const val MAX_HISTORY = 50

        /** Limit of Discord. */
        private const val MAX_CATEGORY_CHANNELS = 50

        private val MEMBER_ACCESS = listOf(
            Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND, Permission.MESSAGE_HISTORY, Permission.MESSAGE_ATTACH_FILES
        )
        // The bot can only grant permissions it has itself.
        private val CHANNEL_PERMISSIONS =
            (MEMBER_ACCESS + Permission.MANAGE_CHANNEL + Permission.MANAGE_PERMISSIONS).toTypedArray()
        private val THREAD_PERMISSIONS = arrayOf(
            Permission.CREATE_PRIVATE_THREADS, Permission.MESSAGE_SEND_IN_THREADS, Permission.MANAGE_THREADS,
            Permission.MESSAGE_HISTORY
        )

        fun isTeam(member: Member, ticket: Ticket): Boolean =
            member.hasPermission(Permission.ADMINISTRATOR) || member.roles.any { it.idLong in ticket.teamRoleIds }
    }
}
