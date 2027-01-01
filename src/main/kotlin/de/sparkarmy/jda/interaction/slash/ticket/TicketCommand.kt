package de.sparkarmy.jda.interaction.slash.ticket

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.archive.ArchiveService
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.ticket.TicketManager
import de.sparkarmy.service.ticket.TicketManager.Problem
import de.sparkarmy.service.ticket.TicketMessages
import de.sparkarmy.service.ticket.TicketService
import de.sparkarmy.service.ticket.TicketService.Ticket
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.context.message.GuildMessageEvent
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.SelectMenus
import io.github.freya022.botcommands.api.components.annotations.ComponentData
import io.github.freya022.botcommands.api.components.annotations.JDAButtonListener
import io.github.freya022.botcommands.api.components.annotations.JDASelectMenuListener
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.components.event.StringSelectEvent
import io.github.freya022.botcommands.api.core.entities.InputUser
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.modals.ModalEvent
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.annotations.ModalData
import io.github.freya022.botcommands.api.modals.annotations.ModalHandler
import io.github.freya022.botcommands.api.modals.annotations.ModalInput
import io.github.freya022.botcommands.api.modals.create
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.selections.EntitySelectMenu
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.callbacks.IModalCallback
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import kotlin.time.Duration.Companion.minutes

/** Button of a panel, created by `/ticket-panel`. */
internal const val TICKET_OPEN = "Ticket: open"

/** Added: select menu of a multi panel, its values are the ids of the panels. */
internal const val TICKET_MENU = "Ticket: menu"
private const val JOIN = "Ticket: join"
private const val CLAIM = "Ticket: claim"
private const val ASSIGN = "Ticket: assign"
private const val CLOSE = "Ticket: close"
private const val REQUEST_CLOSE = "Ticket: request close"
private const val CLOSE_ACCEPT = "Ticket: accept close"
private const val CLOSE_DENY = "Ticket: deny close"
private const val RATE = "Ticket: rate"

private val logger = KotlinLogging.logger {}

/**
 * Command: /ticket
 *
 * Added: everything around single tickets, including the buttons in them. The command is visible to
 * everyone, as team roles are set per panel; [TicketManager] checks who may do what.
 */
@Command
@BService
class TicketCommand(
    private val service: TicketService,
    private val ticketManager: TicketManager,
    private val buttons: Buttons,
    private val modals: Modals,
    // Added: to choose a panel for a ticket from a message.
    private val selectMenus: SelectMenus,
    // Added: archived tickets have to be restored before they are reopened.
    private val archiveService: ArchiveService
) : GuildApplicationCommandProvider, TicketManager.Buttons {

    /** The questions travel along, as the panel can be changed while the modal is open. */
    // Changed: and so does the message the ticket is opened from.
    data class PendingTicket(val panelId: Long, val questions: List<String>, val source: TicketManager.Source? = null)

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.MOD_TICKET) != true) return

        // Added: in the context menu of messages. Admins can restrict it in the server settings.
        manager.messageCommand("Ticket erstellen", ::openFromMessage) {
            customOption("localizationContext")
        }

        manager.ofSubcommands("ticket") {
            subcommand("add", ::add) {
                description = "Adds a person to this ticket (team only)"
                option("user") { description = "Who is added" }
                customOption("localizationContext")
            }
            subcommand("remove", ::remove) {
                description = "Removes a person from this ticket (team only)"
                option("user") { description = "Who is removed" }
                customOption("localizationContext")
            }
            subcommand("release", ::release) {
                description = "Makes this ticket available to the whole team again (team only)"
                customOption("localizationContext")
            }
            subcommand("reopen", ::reopen) {
                description = "Reopens a closed ticket (team only)"
                option("id") { description = "Number of the ticket" }
                customOption("localizationContext")
            }
        }
    }

    // Buttons: they work after a restart, and again once a closed ticket is reopened.

    override suspend fun ticket(ticketId: Long, texts: Texts): List<ActionRowChildComponent> = listOf(
        buttons.primary(texts["button.claim"]).persistent { bindTo(CLAIM, ticketId); noTimeout() },
        buttons.secondary(texts["button.assign"]).persistent { bindTo(ASSIGN, ticketId); noTimeout() },
        buttons.secondary(texts["button.solved"]).persistent { bindTo(REQUEST_CLOSE, ticketId); noTimeout() },
        buttons.danger(texts["button.close"]).persistent { bindTo(CLOSE, ticketId); noTimeout() }
    )

    override suspend fun join(ticketId: Long, texts: Texts): ActionRowChildComponent =
        buttons.primary(texts["button.join"]).persistent { bindTo(JOIN, ticketId); noTimeout() }

    override suspend fun rating(ticketId: Long): List<ActionRowChildComponent> = (1..MAX_STARS).map { stars ->
        buttons.secondary("$stars ⭐").persistent { bindTo(RATE, ticketId, stars); noTimeout() }
    }

    /** Added: clicked in the DM after a ticket was closed, so there is no guild in the event. */
    @JDAButtonListener(RATE)
    suspend fun onRateButton(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @ComponentData stars: Int,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        event.deferEdit().await()
        val ticket = service.findForRating(ticketId)
        if (ticket == null || ticket.openerId != event.user.idLong) return answer(event.hook, localizationContext, "ticket.not_found")
        if (!service.rate(ticketId, stars)) return answer(event.hook, localizationContext, "ticket.rating_closed")

        // DMs arrive on the first shard, the server can be on another one.
        val guild = event.jda.shardManager?.getGuildById(ticket.guildId) ?: event.jda.getGuildById(ticket.guildId)
        if (guild != null) ticketManager.postRating(guild, ticket, stars)
        replace(event, TicketMessages.rated(stars, Texts.of(ticket.guildId)))
    }

    /** Added: opens a ticket about a message, e.g. to report it. */
    suspend fun openFromMessage(
        event: GuildMessageEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val message = event.target
        val source = TicketManager.Source(
            message.author.idLong, message.jumpUrl, message.contentRaw,
            message.attachments.map { "[${it.fileName}](${it.url})" }
        )
        val panels = service.listPanels(event.guild.idLong)
            .filter { ticketManager.checkOpener(it, event.member) == null }
            .take(StringSelectMenu.OPTIONS_MAX_AMOUNT)
        when (panels.size) {
            0 -> event.reply(localizationContext.localizeUser("ticket.no_panel")).setEphemeral(true).await()
            1 -> openPanel(event, panels.single().id, localizationContext, source)
            else -> {
                val menu = selectMenus.stringSelectMenu().ephemeral {
                    panels.forEach { addOption(it.title, it.id.toString()) }
                    timeout(CHOICE_TIMEOUT)
                    bindTo { choice -> openPanel(choice, choice.values.first().toLong(), localizationContext, source) }
                }
                event.reply(localizationContext.localizeUser("ticket.choose_panel"))
                    .setComponents(ActionRow.of(menu)).setEphemeral(true).await()
            }
        }
    }

    @JDAButtonListener(TICKET_OPEN)
    suspend fun onOpenButton(
        event: ButtonEvent,
        @ComponentData panelId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = openPanel(event, panelId, localizationContext)

    /** Added: the same with a select menu. */
    @JDASelectMenuListener(TICKET_MENU)
    suspend fun onMenu(
        event: StringSelectEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        openPanel(event, event.values.first().toLong(), localizationContext)
        // Otherwise the choice stays selected, and whoever cancels the questions cannot choose it again.
        event.message.editMessageComponents(event.message.components).useComponentsV2().queue(null) {
            logger.debug { "The ticket menu in channel ${event.channel.id} could not be reset: $it" }
        }
    }

    /** Changed: also for the context menu, which passes the message as [source]. */
    private suspend fun <T> openPanel(
        event: T, panelId: Long, localizationContext: AppLocalizationContext, source: TicketManager.Source? = null
    ) where T : IReplyCallback, T : IModalCallback {
        val guild = event.guild ?: return
        val panel = service.findPanel(panelId, guild.idLong)
        // Added: before anybody answers the questions.
        val refusal = panel?.let { ticketManager.checkOpener(it, event.member ?: return) }
        if (refusal != null) {
            event.reply(text(localizationContext, refusal)).setEphemeral(true).await()
            return
        }
        if (panel == null || panel.questions.isEmpty()) {
            val hook = event.deferReply(true).await()
            openTicket(hook, event.member ?: return, panelId, emptyList(), localizationContext, source)
            return
        }
        // Has to be the first answer, therefore nothing else is checked before.
        val modal = modals.create(panel.title.take(MAX_MODAL_TITLE)) {
            panel.questions.forEachIndexed { index, question ->
                label(question) {
                    child = TextInput("answer$index", TextInputStyle.PARAGRAPH, isRequired = true) {
                        maxLength = MAX_ANSWER_LENGTH
                    }
                }
            }
            bindTo(TICKET_OPEN, PendingTicket(panelId, panel.questions, source))
        }
        event.replyModal(modal).queue()
    }

    /** A modal has at most 5 fields; those which were not in it are null. */
    @ModalHandler(TICKET_OPEN)
    suspend fun onOpen(
        event: ModalEvent,
        @ModalData pending: PendingTicket,
        @ModalInput("answer0") answer0: String?,
        @ModalInput("answer1") answer1: String?,
        @ModalInput("answer2") answer2: String?,
        @ModalInput("answer3") answer3: String?,
        @ModalInput("answer4") answer4: String?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val answers = pending.questions.zip(listOf(answer0, answer1, answer2, answer3, answer4)) { question, answer ->
            question to answer.orEmpty()
        }
        openTicket(hook, event.member ?: return, pending.panelId, answers, localizationContext, pending.source)
    }

    private suspend fun openTicket(
        hook: InteractionHook,
        member: Member,
        panelId: Long,
        answers: List<Pair<String, String>>,
        ctx: AppLocalizationContext,
        source: TicketManager.Source?
    ) {
        val panel = service.findPanel(panelId, member.guild.idLong) ?: return answer(hook, ctx, "ticket.panel_gone")
        val result = ticketManager.open(member.guild, panel, member, answers, this, source)
        hook.sendMessage(text(ctx, result)).setEphemeral(true).await()
    }

    /** Changed: shared with the check before the questions. */
    private fun text(ctx: AppLocalizationContext, result: TicketManager.OpenResult): String {
        val channel = "channel" to "<#${result.channelId}>"
        return when {
            result.problem == null -> ctx.localizeUser("ticket.opened", channel)
            result.problem == Problem.ALREADY_OPEN && result.channelId != null ->
                ctx.localizeUser("ticket.already_open_channel", channel)
            result.problem == Problem.OUTSIDE_HOURS ->
                ctx.localizeUser(result.problem.key, "time" to "<t:${result.opensAt}:F>")
            else -> ctx.localizeUser(result.problem.key)
        }
    }

    @JDAButtonListener(JOIN)
    suspend fun onJoinButton(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val ticket = find(hook, event.member, ticketId, localizationContext) ?: return
        val problem = ticketManager.join(event.guild!!, ticket, event.member!!)
        if (problem != null) answer(hook, localizationContext, problem.key)
        else answer(hook, localizationContext, "ticket.joined", "channel" to "<#${ticket.channelId}>")
    }

    @JDAButtonListener(CLAIM)
    suspend fun onClaimButton(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val ticket = find(hook, event.member, ticketId, localizationContext) ?: return
        val problem = ticketManager.claim(event.guild!!, ticket, event.member!!)
        answer(hook, localizationContext, problem?.key ?: "ticket.claimed")
    }

    @JDAButtonListener(ASSIGN)
    suspend fun onAssignButton(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!checkTeam(event, ticketId, localizationContext)) return
        val modal = modals.create(localizationContext.localizeUser("ticket.assign_title")) {
            label(
                localizationContext.localizeUser("ticket.assign_label"), -1, null,
                EntitySelectMenu.create("user", EntitySelectMenu.SelectTarget.USER).build()
            )
            bindTo(ASSIGN, ticketId)
        }
        event.replyModal(modal).queue()
    }

    /** Before opening a modal. Checked again on submit, this only spares others the modal. */
    private suspend fun checkTeam(event: ButtonEvent, ticketId: Long, ctx: AppLocalizationContext): Boolean {
        val member = event.member ?: return false
        val ticket = service.findTicket(ticketId, member.guild.idLong)
        if (ticket != null && TicketManager.isTeam(member, ticket)) return true
        val key = if (ticket == null) "ticket.not_found" else Problem.NOT_TEAM.key
        event.reply(ctx.localizeUser(key)).setEphemeral(true).queue()
        return false
    }

    @ModalHandler(ASSIGN)
    suspend fun onAssign(
        event: ModalEvent,
        @ModalData ticketId: Long,
        @ModalInput("user") user: InputUser?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val ticket = find(hook, event.member, ticketId, localizationContext) ?: return
        val target = user?.member ?: return answer(hook, localizationContext, "ticket.member_needed")
        val problem = ticketManager.assign(event.guild!!, ticket, event.member!!, target)
        answer(hook, localizationContext, problem?.key ?: "ticket.assigned")
    }

    @JDAButtonListener(CLOSE)
    suspend fun onCloseButton(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        // Added: only the team can close tickets.
        if (!checkTeam(event, ticketId, localizationContext)) return
        val modal = modals.create(localizationContext.localizeUser("ticket.close_title")) {
            label(localizationContext.localizeUser("ticket.close_reason")) {
                child = TextInput("reason", TextInputStyle.PARAGRAPH, isRequired = false) {
                    maxLength = TicketService.MAX_REASON_LENGTH
                }
            }
            bindTo(CLOSE, ticketId)
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(CLOSE)
    suspend fun onClose(
        event: ModalEvent,
        @ModalData ticketId: Long,
        @ModalInput("reason") reason: String?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val guild = event.guild ?: return
        val ticket = find(hook, event.member, ticketId, localizationContext) ?: return
        val problem = ticketManager.close(guild, ticket, event.member!!, reason?.trim()?.ifEmpty { null })
        // Before locking, see TicketManager.close.
        answer(hook, localizationContext, problem?.key ?: "ticket.closed")
        if (problem == null) lock(hook, guild, ticket, localizationContext)
    }

    private suspend fun lock(
        hook: InteractionHook, guild: net.dv8tion.jda.api.entities.Guild, ticket: Ticket, ctx: AppLocalizationContext
    ) {
        if (!ticketManager.lock(guild, ticket)) answer(hook, ctx, "ticket.lock_failed")
        // Added: only if the panel is set up that way.
        ticketManager.askForRating(guild, ticket, this)
    }

    @JDAButtonListener(REQUEST_CLOSE)
    suspend fun onRequestCloseButton(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val ticket = find(hook, event.member, ticketId, localizationContext) ?: return
        val texts = Texts.of(ticket.guildId)
        val answers = listOf(
            buttons.success(texts["button.close_yes"]).persistent { bindTo(CLOSE_ACCEPT, ticketId); noTimeout() },
            buttons.secondary(texts["button.close_no"]).persistent { bindTo(CLOSE_DENY, ticketId); noTimeout() }
        )
        val problem = ticketManager.requestClose(event.guild!!, ticket, event.member!!, answers)
        answer(hook, localizationContext, problem?.key ?: "ticket.close_requested")
    }

    @JDAButtonListener(CLOSE_ACCEPT)
    suspend fun onCloseAccept(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val ticket = answerRequest(event, ticketId, localizationContext) ?: return
        val guild = event.guild ?: return
        val problem = ticketManager.close(guild, ticket, event.member!!, Texts.of(guild.idLong)["ticket.reason_solved"], requested = true)
        replaceRequest(event, Texts.of(guild.idLong)["ticket.solved"])
        if (problem != null) answer(event.hook, localizationContext, problem.key)
        else lock(event.hook, guild, ticket, localizationContext)
    }

    @JDAButtonListener(CLOSE_DENY)
    suspend fun onCloseDeny(
        event: ButtonEvent,
        @ComponentData ticketId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val ticket = answerRequest(event, ticketId, localizationContext) ?: return
        replaceRequest(event, Texts.of(ticket.guildId)["ticket.stays_open", "user" to "<@${event.user.idLong}>"])
    }

    /** Returns the ticket if whoever clicked opened it, otherwise answers the click. */
    private suspend fun answerRequest(event: ButtonEvent, ticketId: Long, ctx: AppLocalizationContext): Ticket? {
        event.deferEdit().await()
        val ticket = find(event.hook, event.member, ticketId, ctx) ?: return null
        if (ticket.openerId == event.user.idLong) return ticket
        answer(event.hook, ctx, "ticket.close_not_opener")
        return null
    }

    /** Replaces the question together with its buttons. */
    private suspend fun replaceRequest(event: ButtonEvent, text: String) = replace(event, TicketMessages.notice(text))

    private suspend fun replace(event: ButtonEvent, message: MessageCreateData) {
        try {
            event.hook.editOriginal(MessageEditData.fromCreateData(message))
                .setAllowedMentions(emptyList<Message.MentionType>())
                .await()
            buttons.deleteRows(event.message.components)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to replace a question in channel ${event.channel.id}: $e" }
        }
    }

    // Commands

    suspend fun add(
        event: GuildSlashEvent,
        user: InputUser,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = inTicket(event, localizationContext, "ticket.member_added") { ticket ->
        val target = user.member
        if (target == null) "ticket.member_needed"
        else ticketManager.addMember(event.guild, ticket, event.member, target)?.key
    }

    suspend fun remove(
        event: GuildSlashEvent,
        user: InputUser,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = inTicket(event, localizationContext, "ticket.member_removed") { ticket ->
        ticketManager.removeMember(event.guild, ticket, event.member, user.idLong)?.key
    }

    suspend fun release(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = inTicket(event, localizationContext, "ticket.released") { ticket ->
        ticketManager.release(event.guild, ticket, event.member)?.key
    }

    /** Runs [action], which returns the key of a problem, on the ticket the command was used in. */
    private suspend fun inTicket(
        event: GuildSlashEvent, ctx: AppLocalizationContext, successKey: String, action: suspend (Ticket) -> String?
    ) {
        val hook = event.deferReply(true).await()
        val ticket = service.findByChannel(event.channel.idLong) ?: return answer(hook, ctx, "ticket.not_here")
        answer(hook, ctx, action(ticket) ?: successKey)
    }

    /** By number, as commands cannot be used in a locked thread. */
    suspend fun reopen(
        event: GuildSlashEvent,
        id: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        val ticket = find(hook, event.member, id, localizationContext) ?: return
        // Added: otherwise restoring the channel later would bring back the permissions of the closed ticket.
        // Changed: a thread is archived together with the channel above it, nobody could write in it.
        val parentId = ticket.parentId.takeIf { ticket.mode == TicketMode.THREAD }
        if (listOfNotNull(ticket.channelId, parentId).any { archiveService.find(it) != null }) return answer(hook, localizationContext, "ticket.is_archived")
        val problem = ticketManager.reopen(event.guild, ticket, event.member)
        if (problem != null) answer(hook, localizationContext, problem.key)
        else answer(hook, localizationContext, "ticket.reopened", "id" to id)
    }

    /** Always read again, as the state may have changed since the message was posted. */
    private suspend fun find(hook: InteractionHook, member: Member?, id: Long, ctx: AppLocalizationContext): Ticket? {
        val ticket = member?.let { service.findTicket(id, it.guild.idLong) }
        if (ticket == null) answer(hook, ctx, "ticket.not_found")
        return ticket
    }

    private suspend fun answer(
        hook: InteractionHook, ctx: AppLocalizationContext, key: String, vararg args: Pair<String, Any>
    ) {
        hook.sendMessage(ctx.localizeUser(key, *args)).setEphemeral(true).await()
    }

    private companion object {
        /** Limit of Discord. */
        const val MAX_MODAL_TITLE = 45

        /** Added. */
        const val MAX_STARS = 5
        val CHOICE_TIMEOUT = 5.minutes

        /** Five answers and their questions have to fit into one message of 4000 characters. */
        const val MAX_ANSWER_LENGTH = 700
    }
}
