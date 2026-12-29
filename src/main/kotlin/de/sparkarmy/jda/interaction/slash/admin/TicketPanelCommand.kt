package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.slash.ticket.TICKET_OPEN
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.ticket.TicketManager
import de.sparkarmy.service.ticket.TicketService
import de.sparkarmy.service.ticket.TicketService.Panel
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.commands.application.slash.builder.SlashSubcommandBuilder
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.freya022.botcommands.api.modals.ModalEvent
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.annotations.ModalData
import io.github.freya022.botcommands.api.modals.annotations.ModalHandler
import io.github.freya022.botcommands.api.modals.annotations.ModalInput
import io.github.freya022.botcommands.api.modals.create
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.selections.EntitySelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.concrete.Category
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

private const val PANEL_MODAL = "Ticket: panel"

/**
 * Command: /ticket-panel
 *
 * Added: manages the messages with a button which opens a ticket. Separate from /ticket, because
 * Discord only knows permissions for whole commands, and that one is for the team.
 */
@Command
@BService
class TicketPanelCommand(
    private val service: TicketService,
    private val ticketManager: TicketManager,
    private val persistenceService: PersistenceService,
    private val buttons: Buttons,
    private val modals: Modals
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.MOD_TICKET) != true) return

        manager.ofSubcommands("ticket-panel") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("create", ::create) {
                description = "Creates a panel and posts its message"
                option("title") {
                    description = "Title of the panel"
                    lengthRange(1..MAX_TITLE_LENGTH)
                }
                option("channel") { description = "Where the message is posted; threads are created there too" }
                option("mode") {
                    description = "Whether tickets are private threads or own channels"
                    usePredefinedChoices = true
                }
                placeOptions()
            }
            subcommand("edit", ::edit) {
                description = "Changes a panel and updates its message, which is posted again if it was deleted"
                panelOption()
                option("title") {
                    description = "New title"
                    lengthRange(1..MAX_TITLE_LENGTH)
                }
                option("mode") {
                    description = "For new tickets: private threads or own channels"
                    usePredefinedChoices = true
                }
                placeOptions()
                option("pingTeam") { description = "Threads only: stop using the team channel and ping the team roles" }
            }
            subcommand("delete", ::delete) {
                description = "Deletes a panel and its message, but no tickets"
                panelOption()
                customOption("localizationContext")
            }
            subcommand("list", ::list) {
                description = "Lists all panels"
                customOption("localizationContext")
            }
        }
    }

    private fun SlashSubcommandBuilder.panelOption() {
        option("panel") { description = "Number of the panel from /ticket-panel list" }
    }

    private fun SlashSubcommandBuilder.placeOptions() {
        option("category") { description = "Channels only: category for the tickets, otherwise that of the panel" }
        option("teamChannel") {
            description = "Threads only: tells the team here, who join with a button, instead of pinging the roles"
        }
        customOption("localizationContext")
    }

    suspend fun create(
        event: GuildSlashEvent,
        title: String,
        channel: TextChannel,
        mode: TicketMode,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        category: Category? = null,
        teamChannel: GuildMessageChannel? = null
    ) = openModal(
        event, localizationContext,
        Panel(
            guildId = event.guild.idLong,
            channelId = channel.idLong,
            mode = mode,
            categoryId = category?.idLong,
            teamChannelId = teamChannel?.idLong,
            teamRoleIds = emptySet(),
            title = title,
            description = "",
            buttonLabel = ""
        )
    )

    /** Keeps whatever is not given. */
    suspend fun edit(
        event: GuildSlashEvent,
        panel: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        title: String? = null,
        mode: TicketMode? = null,
        category: Category? = null,
        teamChannel: GuildMessageChannel? = null,
        pingTeam: Boolean? = null
    ) {
        val current = service.findPanel(panel, event.guild.idLong) ?: run {
            event.replyLocalizedEphemeral(localizationContext, "ticket.panel_not_found").queue()
            return
        }
        openModal(
            event, localizationContext,
            current.copy(
                title = title ?: current.title,
                mode = mode ?: current.mode,
                categoryId = category?.idLong ?: current.categoryId,
                teamChannelId = if (pingTeam == true) null else teamChannel?.idLong ?: current.teamChannelId
            )
        )
    }

    private fun openModal(event: GuildSlashEvent, ctx: AppLocalizationContext, panel: Panel) {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(ctx, "ticket.permission_denied").queue()
            return
        }
        // Before the admin types all the texts. The roles are only known afterwards.
        ticketManager.checkPanel(event.guild, panel.copy(teamRoleIds = emptySet()))?.let {
            event.replyLocalizedEphemeral(ctx, it.key).queue()
            return
        }

        val titleKey = if (panel.id == 0L) "ticket.panel_create_title" else "ticket.panel_edit_title"
        val modal = modals.create(ctx.localizeUser(titleKey)) {
            label(ctx.localizeUser("ticket.panel_description")) {
                child = TextInput("description", TextInputStyle.PARAGRAPH, isRequired = true) {
                    maxLength = MAX_DESCRIPTION_LENGTH
                    panel.description.ifBlank { null }?.let { value = it }
                }
            }
            label(ctx.localizeUser("ticket.panel_button")) {
                child = TextInput("button", TextInputStyle.SHORT, isRequired = true) {
                    maxLength = MAX_BUTTON_LENGTH
                    panel.buttonLabel.ifBlank { null }?.let { value = it }
                }
            }
            label(ctx.localizeUser("ticket.panel_welcome")) {
                child = TextInput("welcome", TextInputStyle.PARAGRAPH, isRequired = false) {
                    maxLength = MAX_WELCOME_LENGTH
                    panel.welcome?.let { value = it }
                }
            }
            label(ctx.localizeUser("ticket.panel_questions")) {
                child = TextInput("questions", TextInputStyle.PARAGRAPH, isRequired = false) {
                    maxLength = MAX_QUESTIONS * (MAX_QUESTION_LENGTH + 1)
                    panel.questions.joinToString("\n").ifEmpty { null }?.let { value = it }
                }
            }
            label(
                ctx.localizeUser("ticket.panel_roles"), -1, null,
                EntitySelectMenu.create("roles", EntitySelectMenu.SelectTarget.ROLE)
                    .setRequiredRange(1, MAX_TEAM_ROLES)
                    .setDefaultValues(
                        panel.teamRoleIds.filter { event.guild.getRoleById(it) != null }
                            .map { EntitySelectMenu.DefaultValue.role(it) }
                    )
                    .build()
            )
            bindTo(PANEL_MODAL, panel)
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(PANEL_MODAL)
    suspend fun onSubmit(
        event: ModalEvent,
        @ModalData draft: Panel,
        @ModalInput("description") description: String,
        @ModalInput("button") button: String,
        @ModalInput("welcome") welcome: String?,
        @ModalInput("questions") questions: String?,
        @ModalInput("roles") roles: List<Role>?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val hook = event.deferReply(true).await()
        suspend fun answer(key: String, vararg args: Pair<String, Any>) {
            hook.sendMessage(localizationContext.localizeUser(key, *args)).setEphemeral(true).await()
        }

        // The permission may be gone since the modal was opened.
        if (event.member?.hasPermission(Permission.ADMINISTRATOR) != true) return answer("ticket.permission_denied")

        val panel = draft.copy(
            description = description.trim(),
            buttonLabel = button.trim(),
            welcome = welcome?.trim()?.ifEmpty { null },
            questions = questions.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() },
            teamRoleIds = roles.orEmpty().filterNot { it.isPublicRole }.mapTo(linkedSetOf()) { it.idLong }
        )
        if (panel.teamRoleIds.isEmpty()) return answer("ticket.panel_roles_invalid")
        if (panel.questions.size > MAX_QUESTIONS || panel.questions.any { it.length > MAX_QUESTION_LENGTH }) {
            return answer("ticket.panel_too_many_questions")
        }
        ticketManager.checkPanel(guild, panel)?.let { return answer(it.key) }

        val old = if (panel.id == 0L) null else {
            // Otherwise a panel deleted in the meantime would come back.
            service.findPanel(panel.id, guild.idLong) ?: return answer("ticket.panel_not_found")
        }
        persistenceService.ensureGuild(guild.idLong)
        val saved = service.savePanel(panel)
        val openButton = buttons.primary(saved.buttonLabel).persistent {
            bindTo(TICKET_OPEN, saved.id)
            noTimeout()
        }
        val published = ticketManager.publishPanel(guild, saved, openButton)

        ticketManager.postLog(
            guild,
            LogMessages.ticketPanel(
                if (old == null) "Ticket-Panel erstellt" else "Ticket-Panel geändert",
                saved.id, saved.title, event.user.idLong, saved.teamRoleIds,
                old?.let { changes(it, saved) }.orEmpty()
            )
        )
        answer(if (published) "ticket.panel_saved" else "ticket.panel_not_sent", "id" to saved.id)
    }

    /** Names of the changed settings, German like the log. */
    private fun changes(old: Panel, new: Panel): List<String> = listOfNotNull(
        "Titel".takeIf { old.title != new.title },
        "Text".takeIf { old.description != new.description },
        "Button".takeIf { old.buttonLabel != new.buttonLabel },
        "Begrüßung".takeIf { old.welcome != new.welcome },
        "Fragen".takeIf { old.questions != new.questions },
        "Teamrollen".takeIf { old.teamRoleIds != new.teamRoleIds },
        "Thread/Kanal".takeIf { old.mode != new.mode },
        "Kategorie".takeIf { old.categoryId != new.categoryId },
        "Team-Kanal".takeIf { old.teamChannelId != new.teamChannelId }
    )

    suspend fun delete(
        event: GuildSlashEvent,
        panel: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(localizationContext, "ticket.permission_denied").queue()
            return
        }
        val hook = event.deferReply(true).await()
        val found = service.findPanel(panel, event.guild.idLong)
        if (found != null) {
            ticketManager.deletePanel(event.guild, found)
            ticketManager.postLog(
                event.guild,
                LogMessages.ticketPanel(
                    "Ticket-Panel gelöscht", found.id, found.title, event.user.idLong, found.teamRoleIds, emptyList()
                )
            )
        }
        val key = if (found != null) "ticket.panel_deleted" else "ticket.panel_not_found"
        hook.sendMessage(localizationContext.localizeUser(key)).setEphemeral(true).await()
    }

    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(localizationContext, "ticket.permission_denied").queue()
            return
        }
        val panels = service.listPanels(event.guild.idLong)
        if (panels.isEmpty()) {
            event.replyLocalizedEphemeral(localizationContext, "ticket.panel_list_empty").queue()
            return
        }
        val lines = panels.joinToString("\n") { panel ->
            "`#${panel.id}` **${panel.title}** · <#${panel.channelId}> · ${panel.mode}"
        }
        event.reply(localizationContext.localizeUser("ticket.panel_list", "list" to lines).take(Message.MAX_CONTENT_LENGTH))
            .setAllowedMentions(emptyList<Message.MentionType>())
            .setEphemeral(true)
            .queue()
    }

    private companion object {
        // As in V0.5.0.0.
        const val MAX_TITLE_LENGTH = 100
        const val MAX_DESCRIPTION_LENGTH = 2000
        const val MAX_BUTTON_LENGTH = 80
        const val MAX_WELCOME_LENGTH = 1000

        /** Fields of a modal and length of their labels, limits of Discord. */
        const val MAX_QUESTIONS = 5
        const val MAX_QUESTION_LENGTH = 45

        const val MAX_TEAM_ROLES = 10
    }
}
