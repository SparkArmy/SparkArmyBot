package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleRules
import de.sparkarmy.jda.interaction.slash.ticket.TicketPanelPublisher
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.ticket.TicketColor
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.ticket.SupportHours
import de.sparkarmy.service.ticket.TicketManager
import de.sparkarmy.service.ticket.TicketService
import de.sparkarmy.service.ticket.TicketService.Options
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
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.emoji.CustomEmoji
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.interactions.InteractionHook
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.time.ZoneId
import java.util.Locale
import net.dv8tion.jda.api.entities.Guild as JDAGuild

private const val ACCESS_MODAL = "Ticket: access"
private const val HOURS_MODAL = "Ticket: hours"

/**
 * Command: /ticket-settings
 *
 * Added: further settings of the panels from `/ticket-panel`, whose modal has no space left for them.
 * Every answer shows all settings, so using a subcommand without options only looks them up.
 */
@Command
@BService
class TicketSettingsCommand(
    private val service: TicketService,
    private val ticketManager: TicketManager,
    private val publisher: TicketPanelPublisher,
    private val modals: Modals
) : GuildApplicationCommandProvider {

    data class PendingHours(val panelId: Long, val blockTickets: Boolean, val timezone: String)

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.MOD_TICKET) != true) return

        manager.ofSubcommands("ticket-settings") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("general", ::general) {
                description = "Shows or changes button, limit, automatic closing and rating of a panel"
                panelOption()
                option("color") {
                    description = "Color of the button"
                    usePredefinedChoices = true
                }
                option("emoji") { description = "Emoji of the button, - removes it" }
                option("name") {
                    description = "Name of new tickets; {number} and {panel} are replaced, - for the default"
                    lengthRange(1..MAX_NAME_LENGTH)
                }
                option("maxTickets") {
                    description = "How many open tickets each person may have"
                    valueRange(1L..MAX_OPEN)
                }
                option("closeOnLeave") { description = "Close tickets of people who leave the server" }
                option("closeAfterDays") {
                    description = "Days without an answer to the team, then a warning and closing a day later; 0 = never"
                    valueRange(0L..MAX_DAYS)
                }
                option("rating") { description = "Ask for a rating by DM after closing" }
                customOption("localizationContext")
            }
            subcommand("access", ::access) {
                description = "Sets which roles may open tickets with a panel"
                panelOption()
                customOption("localizationContext")
            }
            subcommand("hours", ::hours) {
                description = "Sets when the team is there"
                panelOption()
                option("blockTickets") { description = "No tickets outside of these hours, instead of only a notice" }
                option("timezone") { description = "For example Europe/Berlin (default)" }
                customOption("localizationContext")
            }
        }
    }

    private fun SlashSubcommandBuilder.panelOption() {
        option("panel") { description = "Number of the panel from /ticket-panel list" }
    }

    suspend fun general(
        event: GuildSlashEvent,
        panel: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        color: TicketColor? = null,
        emoji: String? = null,
        name: String? = null,
        maxTickets: Long? = null,
        closeOnLeave: Boolean? = null,
        closeAfterDays: Long? = null,
        rating: Boolean? = null
    ) {
        val hook = event.deferReply(true).await()
        val current = service.findPanel(panel, event.guild.idLong)
        val removesEmoji = emoji?.trim() == "-"
        val scheme = name?.trim()
        val problem = when {
            !event.member.hasPermission(Permission.ADMINISTRATOR) -> "ticket.permission_denied"
            current == null -> "ticket.panel_not_found"
            emoji != null && !removesEmoji && !isUsable(event.guild, emoji) -> "ticket.emoji_invalid"
            scheme != null && scheme != "-" && !TicketManager.isNameScheme(scheme) -> "ticket.name_invalid"
            closeAfterDays != null && closeAfterDays > TicketManager.MAX_THREAD_DAYS && current.mode == TicketMode.THREAD ->
                "ticket.close_days_thread"
            else -> null
        }
        if (problem != null) {
            hook.sendMessage(localizationContext.localizeUser(
                // The braces would be replaced in the text itself.
                problem, "number" to "{number}", "panel" to "{panel}"
            )).setEphemeral(true).await()
            return
        }
        save(hook, event.member, localizationContext, current!!) {
            it.copy(
                color = color ?: it.color,
                emoji = if (removesEmoji) null else emoji?.trim() ?: it.emoji,
                nameScheme = if (scheme == "-") null else scheme ?: it.nameScheme,
                maxOpen = maxTickets?.toInt() ?: it.maxOpen,
                closeOnLeave = closeOnLeave ?: it.closeOnLeave,
                closeAfterDays = closeAfterDays?.toInt() ?: it.closeAfterDays,
                rating = rating ?: it.rating
            )
        }
    }

    /** Discord refuses the whole message if it contains an emoji the bot cannot use. */
    private suspend fun isUsable(guild: JDAGuild, text: String): Boolean {
        val emoji = ReactionRoleRules.parseEmoji(text) ?: return false
        if (emoji !is CustomEmoji) return true
        return try {
            guild.retrieveEmojiById(emoji.idLong).await()
            true
        } catch (_: ErrorResponseException) {
            false
        }
    }

    suspend fun access(
        event: GuildSlashEvent,
        panel: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val current = find(event, panel, localizationContext) ?: return
        fun menu(id: String, roles: Set<Long>) = EntitySelectMenu.create(id, EntitySelectMenu.SelectTarget.ROLE)
            .setRequiredRange(1, EntitySelectMenu.OPTIONS_MAX_AMOUNT)
            .setRequired(false)
            .setDefaultValues(roles.filter { event.guild.getRoleById(it) != null }.map { EntitySelectMenu.DefaultValue.role(it) })
            .build()

        val modal = modals.create(localizationContext.localizeUser("ticket.access_title")) {
            label(localizationContext.localizeUser("ticket.access_allowed"), -1, null, menu("allowed", current.options.allowedRoleIds))
            label(localizationContext.localizeUser("ticket.access_denied"), -1, null, menu("denied", current.options.deniedRoleIds))
            bindTo(ACCESS_MODAL, panel)
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(ACCESS_MODAL)
    suspend fun onAccess(
        event: ModalEvent,
        @ModalData panelId: Long,
        @ModalInput("allowed") allowed: List<Role>?,
        @ModalInput("denied") denied: List<Role>?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        // Members do not have @everyone in their list of roles, it would lock out everybody.
        fun ids(roles: List<Role>?) = roles.orEmpty().filterNot { it.isPublicRole }.mapTo(linkedSetOf()) { it.idLong }
        submit(event, panelId, localizationContext) { it.copy(allowedRoleIds = ids(allowed), deniedRoleIds = ids(denied)) }
    }

    suspend fun hours(
        event: GuildSlashEvent,
        panel: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        blockTickets: Boolean? = null,
        timezone: String? = null
    ) {
        val current = find(event, panel, localizationContext) ?: return
        val zone = timezone?.trim() ?: current.options.timezone
        if (zone.length > MAX_TIMEZONE_LENGTH || runCatching { ZoneId.of(zone) }.isFailure) {
            event.replyLocalizedEphemeral(localizationContext, "ticket.timezone_invalid").queue()
            return
        }
        val modal = modals.create(localizationContext.localizeUser("ticket.hours_title")) {
            label(localizationContext.localizeUser("ticket.hours_label")) {
                child = TextInput(
                    "hours", TextInputStyle.PARAGRAPH, isRequired = false, placeholder = "Mo-Fr 9:00-17:00\nSa 10:00-14:00"
                ) {
                    maxLength = MAX_HOURS_LENGTH
                    current.options.supportHours?.let { value = it }
                }
            }
            bindTo(HOURS_MODAL, PendingHours(panel, blockTickets ?: current.options.blockOutsideHours, zone))
        }
        event.replyModal(modal).queue()
    }

    @ModalHandler(HOURS_MODAL)
    suspend fun onHours(
        event: ModalEvent,
        @ModalData pending: PendingHours,
        @ModalInput("hours") hours: String?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val text = hours?.trim()?.ifEmpty { null }
        if (text != null && SupportHours.parse(text) == null) {
            event.replyLocalizedEphemeral(localizationContext, "ticket.hours_invalid").queue()
            return
        }
        submit(event, pending.panelId, localizationContext) {
            it.copy(supportHours = text, blockOutsideHours = pending.blockTickets, timezone = pending.timezone)
        }
    }

    private suspend fun find(event: GuildSlashEvent, panelId: Long, ctx: AppLocalizationContext): Panel? {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(ctx, "ticket.permission_denied").queue()
            return null
        }
        val panel = service.findPanel(panelId, event.guild.idLong)
        if (panel == null) event.replyLocalizedEphemeral(ctx, "ticket.panel_not_found").queue()
        return panel
    }

    private suspend fun submit(
        event: ModalEvent, panelId: Long, ctx: AppLocalizationContext, change: (Options) -> Options
    ) {
        val hook = event.deferReply(true).await()
        val member = event.member ?: return
        // Both may have changed since the modal was opened.
        val panel = service.findPanel(panelId, member.guild.idLong)
        val problem = when {
            !member.hasPermission(Permission.ADMINISTRATOR) -> "ticket.permission_denied"
            panel == null -> "ticket.panel_not_found"
            else -> null
        }
        if (problem != null) hook.sendMessage(ctx.localizeUser(problem)).setEphemeral(true).await()
        else save(hook, member, ctx, panel!!, change)
    }

    /** Saves the changed settings and answers with all of them. */
    private suspend fun save(
        hook: InteractionHook, member: Member, ctx: AppLocalizationContext, panel: Panel, change: (Options) -> Options
    ) {
        val old = panel.options
        val new = change(old)
        var notice: String? = null
        if (new != old) {
            val saved = service.savePanel(panel.copy(options = new))
            // Only these two are visible in the message.
            val isVisible = new.color != old.color || new.emoji != old.emoji
            val published = !isVisible || publisher.publish(member.guild, saved)
            notice = if (published) "ticket.settings_saved" else "ticket.panel_not_sent"
            ticketManager.postLog(
                member.guild,
                LogMessages.of(member.guild.idLong).ticketPanel(
                    "panel_changed", panel.id, panel.title, member.idLong, emptySet(), changes(old, new)
                )
            )
        }
        val text = listOfNotNull(
            notice?.let { ctx.localizeUser(it, "id" to panel.id) }, describe(ctx, panel, new, service.ratings(panel.id))
        ).joinToString("\n\n")
        hook.sendMessage(text.take(Message.MAX_CONTENT_LENGTH))
            .setAllowedMentions(emptyList<Message.MentionType>())
            .setEphemeral(true)
            .await()
    }

    private fun describe(ctx: AppLocalizationContext, panel: Panel, options: Options, ratings: List<Int>): String {
        fun text(key: String) = ctx.localizeUser("ticket.settings.$key")
        fun yesNo(value: Boolean) = text(if (value) "yes" else "no")
        fun roles(ids: Set<Long>, none: String) = ids.joinToString(" ") { "<@&$it>" }.ifEmpty { text(none) }

        val rating = yesNo(options.rating) + if (ratings.isEmpty()) "" else
            " · Ø ${String.format(Locale.ROOT, "%.1f", ratings.average())} ⭐ (${ratings.size})"
        val hours = options.supportHours?.let {
            "$it\n(${options.timezone}, ${text(if (options.blockOutsideHours) "hours_block" else "hours_notice")})"
        }
        return "**#${panel.id} ${panel.title}**\n" + listOf(
            "button" to listOfNotNull(text("color_${options.color.name.lowercase()}"), options.emoji).joinToString(" "),
            "name" to "`${options.nameScheme ?: TicketManager.DEFAULT_NAME_SCHEME}`",
            "max_open" to options.maxOpen.toString(),
            "close_on_leave" to yesNo(options.closeOnLeave),
            "close_after_days" to if (options.closeAfterDays == 0) text("never") else options.closeAfterDays.toString(),
            "rating" to rating,
            "allowed" to roles(options.allowedRoleIds, "everyone"),
            "denied" to roles(options.deniedRoleIds, "nobody"),
            "hours" to (hours ?: text("always"))
        ).joinToString("\n") { (key, value) -> "**${text(key)}:** $value" }
    }

    /** Keys of the changed settings, see [LogMessages]. */
    private fun changes(old: Options, new: Options): List<String> = listOfNotNull(
        "color".takeIf { old.color != new.color },
        "emoji".takeIf { old.emoji != new.emoji },
        "name_scheme".takeIf { old.nameScheme != new.nameScheme },
        "max_open".takeIf { old.maxOpen != new.maxOpen },
        "auto_close".takeIf {
            old.closeOnLeave != new.closeOnLeave || old.closeAfterDays != new.closeAfterDays
        },
        "rating".takeIf { old.rating != new.rating },
        "allowed_roles".takeIf { old.allowedRoleIds != new.allowedRoleIds },
        "denied_roles".takeIf { old.deniedRoleIds != new.deniedRoleIds },
        "support_hours".takeIf {
            old.supportHours != new.supportHours || old.timezone != new.timezone ||
                old.blockOutsideHours != new.blockOutsideHours
        }
    )

    private companion object {
        const val MAX_OPEN = 10L
        const val MAX_NAME_LENGTH = 89
        const val MAX_DAYS = 30L

        // As in V0.11.4.0.
        const val MAX_HOURS_LENGTH = 500
        const val MAX_TIMEZONE_LENGTH = 50
    }
}
