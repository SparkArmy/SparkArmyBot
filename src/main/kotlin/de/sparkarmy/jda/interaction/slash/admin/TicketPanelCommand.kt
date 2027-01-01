package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.slash.ticket.TicketPanelPublisher
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.ticket.MultiPanelLayout
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.ticket.TicketManager
import de.sparkarmy.service.ticket.TicketMessages
import de.sparkarmy.service.ticket.TicketService
import de.sparkarmy.service.ticket.TicketService.MultiPanel
import de.sparkarmy.service.ticket.TicketService.Panel
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.commands.application.slash.builder.SlashSubcommandBuilder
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
import net.dv8tion.jda.api.components.selections.SelectOption
import net.dv8tion.jda.api.components.selections.StringSelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.concrete.Category
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

private const val PANEL_MODAL = "Ticket: panel"
private const val MULTI_MODAL = "Ticket: multi panel"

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
    // Changed: creates the buttons, shared with /ticket-settings.
    private val publisher: TicketPanelPublisher,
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
                designOptions()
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
                designOptions()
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
            // Added: one message for several panels.
            subcommand("multi-create", ::multiCreate) {
                description = "Posts one message which offers several existing panels"
                option("title") {
                    description = "Title of the message"
                    lengthRange(1..MAX_TITLE_LENGTH)
                }
                option("channel") { description = "Where the message is posted; the tickets stay where their panels are" }
                multiOptions()
            }
            subcommand("multi-edit", ::multiEdit) {
                description = "Changes a multi panel and updates its message, which is posted again if it was deleted"
                multiOption()
                option("title") {
                    description = "New title"
                    lengthRange(1..MAX_TITLE_LENGTH)
                }
                multiOptions()
            }
            subcommand("multi-delete", ::multiDelete) {
                description = "Deletes a multi panel and its message, but not the panels"
                multiOption()
                customOption("localizationContext")
            }
        }
    }

    private fun SlashSubcommandBuilder.panelOption() {
        option("panel") { description = "Number of the panel from /ticket-panel list" }
    }

    private fun SlashSubcommandBuilder.multiOption() {
        option("multiPanel") { description = "Number of the multi panel from /ticket-panel list" }
    }

    /** Added. */
    private fun SlashSubcommandBuilder.designOptions() {
        option("color") { description = "Color of the message like #3498DB, - for the default" }
        option("image") { description = "Link to an image below the text, - removes it" }
    }

    private fun SlashSubcommandBuilder.multiOptions() {
        designOptions()
        option("dropdown") { description = "Select menu instead of buttons (default: buttons)" }
        option("layout") {
            description = "How the panels are shown (default: list), button next to text only with at most 12 panels"
            usePredefinedChoices = true
        }
        option("keepMessages") { description = "Keep the single messages of the panels as well (default: no)" }
        customOption("localizationContext")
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
        teamChannel: GuildMessageChannel? = null,
        color: String? = null,
        image: String? = null
    ) = openModal(
        event, localizationContext, Design(color, image),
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
        pingTeam: Boolean? = null,
        color: String? = null,
        image: String? = null
    ) {
        val current = service.findPanel(panel, event.guild.idLong) ?: run {
            event.replyLocalizedEphemeral(localizationContext, "ticket.panel_not_found").queue()
            return
        }
        openModal(
            event, localizationContext, Design(color, image),
            current.copy(
                title = title ?: current.title,
                mode = mode ?: current.mode,
                categoryId = category?.idLong ?: current.categoryId,
                teamChannelId = if (pingTeam == true) null else teamChannel?.idLong ?: current.teamChannelId
            )
        )
    }

    /** Added: what was typed for the look of a message. Null keeps what there is, "-" removes it. */
    private class Design(private val color: String?, private val image: String?) {

        /** The localization key of what is wrong, or null. */
        val problem: String?
            get() = when {
                color != null && color.trim() != "-" && !COLOR.matches(color.trim()) -> "ticket.color_invalid"
                image != null && image.trim() != "-" && !HoneypotService.isImageUrl(image.trim()) -> "honeypot.image_invalid"
                else -> null
            }

        fun color(current: Int?): Int? = when (val text = color?.trim()) {
            null -> current
            "-" -> null
            else -> text.removePrefix("#").toInt(16)
        }

        fun image(current: String?): String? = if (image == null) current else image.trim().takeIf { it != "-" }
    }

    private fun openModal(event: GuildSlashEvent, ctx: AppLocalizationContext, design: Design, former: Panel) {
        // Added: before the texts are typed.
        design.problem?.let {
            event.replyLocalizedEphemeral(ctx, it).queue()
            return
        }
        val panel = former.copy(accentColor = design.color(former.accentColor), imageUrl = design.image(former.imageUrl))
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

        val old = if (draft.id == 0L) null else {
            // Otherwise a panel deleted in the meantime would come back.
            service.findPanel(draft.id, guild.idLong) ?: return answer("ticket.panel_not_found")
        }
        val panel = draft.copy(
            // Added: both may have been changed by other commands since the modal was opened.
            messageId = old?.messageId,
            options = old?.options ?: draft.options,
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

        persistenceService.ensureGuild(guild.idLong)
        val saved = service.savePanel(panel)
        val published = publisher.publish(guild, saved)

        ticketManager.postLog(
            guild,
            LogMessages.of(guild.idLong).ticketPanel(
                if (old == null) "panel_created" else "panel_changed",
                saved.id, saved.title, event.user.idLong, saved.teamRoleIds,
                old?.let { changes(it, saved) }.orEmpty()
            )
        )
        answer(if (published) "ticket.panel_saved" else "ticket.panel_not_sent", "id" to saved.id)
        // Added: refused the panel before, although the team may see the channel through another role.
        val hidden = ticketManager.rolesWithoutAccess(guild, saved)
        if (hidden.isNotEmpty()) {
            answer("ticket.team_cannot_see", "roles" to hidden.joinToString { it.asMention }, "channel" to "<#${saved.channelId}>")
        }
    }

    /** Keys of the changed settings, see [LogMessages]. */
    private fun changes(old: Panel, new: Panel): List<String> = listOfNotNull(
        "title".takeIf { old.title != new.title },
        "text".takeIf { old.description != new.description },
        "button".takeIf { old.buttonLabel != new.buttonLabel },
        "accent_color".takeIf { old.accentColor != new.accentColor },
        "image".takeIf { old.imageUrl != new.imageUrl },
        "welcome".takeIf { old.welcome != new.welcome },
        "questions".takeIf { old.questions != new.questions },
        "team_roles".takeIf { old.teamRoleIds != new.teamRoleIds },
        "mode".takeIf { old.mode != new.mode },
        "category".takeIf { old.categoryId != new.categoryId },
        "team_channel".takeIf { old.teamChannelId != new.teamChannelId }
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
            // Added: multi panels lose the button, and disappear with their last one.
            val multiPanels = publisher.multiPanelsWith(found)
            ticketManager.deletePanel(event.guild, found)
            for (multi in multiPanels) {
                val rest = multi.panelIds - found.id
                if (rest.isEmpty()) ticketManager.deleteMultiPanel(event.guild, multi)
                else publisher.publish(event.guild, service.saveMultiPanel(multi.copy(panelIds = rest)))
            }
            ticketManager.postLog(
                event.guild,
                LogMessages.of(event.guild.idLong).ticketPanel(
                    "panel_deleted", found.id, found.title, event.user.idLong, found.teamRoleIds, emptyList()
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
        } + service.listMultiPanels(event.guild.idLong).joinToString("") { multi ->
            // Added: numbered on their own, so they need another name.
            "\nMulti `#${multi.id}` **${multi.title}** · <#${multi.channelId}> · " + multi.panelIds.joinToString { "#$it" }
        }
        event.reply(localizationContext.localizeUser("ticket.panel_list", "list" to lines).take(Message.MAX_CONTENT_LENGTH))
            .setAllowedMentions(emptyList<Message.MentionType>())
            .setEphemeral(true)
            .queue()
    }

    // Added: multi panels.

    /** What the modal needs besides its own fields. */
    data class PendingMultiPanel(val multi: MultiPanel, val keepMessages: Boolean)

    suspend fun multiCreate(
        event: GuildSlashEvent,
        title: String,
        channel: TextChannel,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        dropdown: Boolean = false,
        keepMessages: Boolean = false,
        color: String? = null,
        image: String? = null,
        layout: MultiPanelLayout = MultiPanelLayout.LIST
    ) = if (dropdown && layout == MultiPanelLayout.BESIDE) {
        event.replyLocalizedEphemeral(localizationContext, "ticket.multi_layout_dropdown").queue()
    } else openMultiModal(
        event, localizationContext, Design(color, image),
        MultiPanel(
            guildId = event.guild.idLong, channelId = channel.idLong, title = title, description = "",
            dropdown = dropdown, layout = layout, panelIds = emptySet()
        ),
        keepMessages
    )

    /** Keeps whatever is not given. */
    suspend fun multiEdit(
        event: GuildSlashEvent,
        multiPanel: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        title: String? = null,
        dropdown: Boolean? = null,
        keepMessages: Boolean = false,
        color: String? = null,
        image: String? = null,
        layout: MultiPanelLayout? = null
    ) {
        // Added: a menu cannot be next to the texts.
        if (dropdown == true && layout == MultiPanelLayout.BESIDE) {
            event.replyLocalizedEphemeral(localizationContext, "ticket.multi_layout_dropdown").queue()
            return
        }
        val current = service.findMultiPanel(multiPanel, event.guild.idLong) ?: run {
            event.replyLocalizedEphemeral(localizationContext, "ticket.multi_not_found").queue()
            return
        }
        openMultiModal(
            event, localizationContext, Design(color, image),
            current.copy(
                title = title ?: current.title,
                // Changed: choosing the buttons next to the texts replaces a menu.
                dropdown = dropdown ?: (current.dropdown && layout != MultiPanelLayout.BESIDE),
                layout = layout ?: current.layout
            ),
            keepMessages
        )
    }

    private suspend fun openMultiModal(
        event: GuildSlashEvent, ctx: AppLocalizationContext, design: Design, former: MultiPanel, keepMessages: Boolean
    ) {
        design.problem?.let {
            event.replyLocalizedEphemeral(ctx, it).queue()
            return
        }
        val multi = former.copy(accentColor = design.color(former.accentColor), imageUrl = design.image(former.imageUrl))
        val channel = event.guild.getTextChannelById(multi.channelId)
        // A menu has at most 25 entries, those already chosen must be among them.
        val panels = service.listPanels(event.guild.idLong)
            .sortedByDescending { it.id in multi.panelIds }.take(MAX_MULTI_PANELS).sortedBy { it.id }
        val problem = when {
            !event.member.hasPermission(Permission.ADMINISTRATOR) -> "ticket.permission_denied"
            channel == null -> "ticket.panel_channel_gone"
            !event.guild.selfMember.hasPermission(channel, Permission.VIEW_CHANNEL, Permission.MESSAGE_SEND) ->
                "ticket.multi_cannot_send"
            panels.size < MIN_MULTI_PANELS -> "ticket.multi_too_few"
            else -> null
        }
        if (problem != null) {
            event.replyLocalizedEphemeral(ctx, problem).queue()
            return
        }

        val modal = modals.create(ctx.localizeUser(if (multi.id == 0L) "ticket.multi_create_title" else "ticket.multi_edit_title")) {
            label(ctx.localizeUser("ticket.multi_description")) {
                child = TextInput("description", TextInputStyle.PARAGRAPH, isRequired = true) {
                    maxLength = MAX_DESCRIPTION_LENGTH
                    multi.description.ifBlank { null }?.let { value = it }
                }
            }
            label(
                ctx.localizeUser("ticket.multi_panels"), -1, null,
                StringSelectMenu.create("panels")
                    .addOptions(panels.map { SelectOption.of("#${it.id} ${it.title}".take(SelectOption.LABEL_MAX_LENGTH), it.id.toString()) })
                    .setRequiredRange(MIN_MULTI_PANELS, panels.size)
                    .setDefaultValues(panels.filter { it.id in multi.panelIds }.map { it.id.toString() })
                    .build()
            )
            bindTo(MULTI_MODAL, PendingMultiPanel(multi, keepMessages))
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(MULTI_MODAL)
    suspend fun onMultiSubmit(
        event: ModalEvent,
        @ModalData pending: PendingMultiPanel,
        @ModalInput("description") description: String,
        @ModalInput("panels") selected: List<String>,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val hook = event.deferReply(true).await()
        suspend fun answer(key: String, vararg args: Pair<String, Any>) {
            hook.sendMessage(localizationContext.localizeUser(key, *args)).setEphemeral(true).await()
        }

        if (event.member?.hasPermission(Permission.ADMINISTRATOR) != true) return answer("ticket.permission_denied")
        // Panels and the multi panel may have been deleted since the modal was opened.
        val ids = selected.mapNotNull { it.toLongOrNull() }
        val panels = service.listPanels(guild.idLong).filter { it.id in ids }
        if (panels.size < MIN_MULTI_PANELS) return answer("ticket.multi_too_few")
        val old = if (pending.multi.id == 0L) null else {
            service.findMultiPanel(pending.multi.id, guild.idLong) ?: return answer("ticket.multi_not_found")
        }

        persistenceService.ensureGuild(guild.idLong)
        val saved = service.saveMultiPanel(
            pending.multi.copy(
                messageId = old?.messageId,
                description = description.trim(),
                panelIds = panels.mapTo(linkedSetOf()) { it.id }
            )
        )
        val published = publisher.publish(guild, saved)
        // Only once they can be opened through the new message.
        if (published && !pending.keepMessages) {
            panels.filter { it.id !in old?.panelIds.orEmpty() }.forEach { ticketManager.hidePanel(guild, it) }
        }
        ticketManager.postLog(
            guild,
            LogMessages.of(guild.idLong).ticketPanel(
                if (old == null) "multi_panel_created" else "multi_panel_changed",
                saved.id, saved.title, event.user.idLong, emptySet(), emptyList()
            )
        )
        answer(if (published) "ticket.multi_saved" else "ticket.multi_not_sent", "id" to saved.id)
        // Added: otherwise it would look as if the layout was ignored.
        if (saved.layout == MultiPanelLayout.BESIDE && !saved.dropdown && panels.size > TicketMessages.MAX_BESIDE) {
            answer("ticket.multi_layout_too_many", "max" to TicketMessages.MAX_BESIDE)
        }
    }

    suspend fun multiDelete(
        event: GuildSlashEvent,
        multiPanel: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(localizationContext, "ticket.permission_denied").queue()
            return
        }
        val hook = event.deferReply(true).await()
        val found = service.findMultiPanel(multiPanel, event.guild.idLong)
        if (found != null) {
            ticketManager.deleteMultiPanel(event.guild, found)
            ticketManager.postLog(
                event.guild,
                LogMessages.of(event.guild.idLong).ticketPanel("multi_panel_deleted", found.id, found.title, event.user.idLong, emptySet(), emptyList())
            )
        }
        val key = if (found != null) "ticket.multi_deleted" else "ticket.multi_not_found"
        hook.sendMessage(localizationContext.localizeUser(key)).setEphemeral(true).await()
    }

    private companion object {
        /** Added: options of a select menu, limit of Discord. */
        const val MAX_MULTI_PANELS = 25
        val COLOR = Regex("#?[0-9a-fA-F]{6}")
        const val MIN_MULTI_PANELS = 2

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
