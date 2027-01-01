package de.sparkarmy.service.ticket

import de.sparkarmy.model.ticket.MultiPanelLayout
import de.sparkarmy.service.language.Texts
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import net.dv8tion.jda.api.EmbedBuilder
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.container.ContainerChildComponent
import net.dv8tion.jda.api.components.mediagallery.MediaGallery
import net.dv8tion.jda.api.components.mediagallery.MediaGalleryItem
import net.dv8tion.jda.api.components.section.Section
import net.dv8tion.jda.api.components.selections.SelectOption
import net.dv8tion.jda.api.components.textdisplay.TextDisplay
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.MessageEmbed
import net.dv8tion.jda.api.utils.MarkdownSanitizer
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.awt.Color

/**
 * Added: messages of the ticket system which are visible to several people, therefore in
 * the language of the server. Texts are not escaped: they come from admins, or from the opener of a ticket
 * who can write there anyway. Mentions only ping whoever is allowed explicitly when sending.
 */
object TicketMessages {

    /** Together with the links below the limit of 4000 characters. */
    private const val MAX_SOURCE_LENGTH = 1500
    private const val MAX_SOURCE_FILES = 3

    /** Added: shorter descriptions are left out if there is not enough space. */
    private const val MIN_DESCRIPTION = 20
    private const val MAX_SHORT_TITLE = 80
    private const val PANEL_SEPARATOR = "\n\n"

    /**
     * Added: a message has at most 40 components. Each panel with its button next to it needs three,
     * and the container, its text, the image and the separator one each.
     */
    const val MAX_BESIDE = 12

    private val BLUE = Color(0x34, 0x98, 0xDB)
    private val GREEN = Color(0x2E, 0xCC, 0x71)
    private val GREY = Color(0x95, 0xA5, 0xA6)

    fun panel(panel: TicketService.Panel, button: ActionRowChildComponent): MessageCreateData =
        panelMessage(panel.title, panel.description, panel.accentColor, panel.imageUrl, listOf(listOf(button)))

    /** Added: several panels in one message. [rows] are the rows of buttons, or a single select menu. */
    // Changed: also tells what each of the panels is for.
    fun multiPanel(
        multi: TicketService.MultiPanel, panels: List<TicketService.Panel>, rows: List<List<ActionRowChildComponent>>,
        // Added: one for each panel if they are next to the texts, [rows] is empty then.
        besideButtons: List<Button> = emptyList()
    ): MessageCreateData {
        // Added: also with a select menu.
        if (multi.layout == MultiPanelLayout.COLUMNS) return columns(multi, panels, rows)
        val used = panelText(multi.title, multi.description).length
        val space = Message.MAX_CONTENT_LENGTH_COMPONENT_V2 - used
        val list: List<ContainerChildComponent> = if (besideButtons.isNotEmpty()) {
            // Only needed if all titles are very long and have an emoji of a server.
            val texts = panelTexts(panels, space) ?: panels.map { "**${shorten(it.title, MAX_SHORT_TITLE)}**" }
            panels.zip(texts).zip(besideButtons) { (_, text), button -> Section.of(button, TextDisplay.of(text)) }
        } else {
            listOfNotNull(panelList(panels, space)?.let { TextDisplay.of(it) })
        }
        return panelMessage(multi.title, multi.description, multi.accentColor, multi.imageUrl, rows, list)
    }

    /**
     * Added: title and description of each panel, in at most [maxLength] characters. If they do not fit,
     * the longest descriptions are shortened first. Null if there is no space for any panel.
     */
    internal fun panelList(panels: List<TicketService.Panel>, maxLength: Int): String? =
        panelTexts(panels, maxLength)?.joinToString(PANEL_SEPARATOR)?.ifEmpty { null }

    /** Changed: the text of each panel, for both layouts. Their length includes the separators of the list. */
    private fun panelTexts(panels: List<TicketService.Panel>, maxLength: Int): List<String>? {
        val titles = panels.map { "**${titleOf(it)}**" }
        val space = maxLength - titles.sumOf { it.length } - (panels.size - 1) * PANEL_SEPARATOR.length
        if (space < 0) return null
        // One line break each.
        return titles.zip(descriptions(panels, space - panels.size)) { title, text -> if (text.isEmpty()) title else "$title\n$text" }
    }

    private fun titleOf(panel: TicketService.Panel) = listOfNotNull(panel.options.emoji, panel.title).joinToString(" ")

    /** Added: the descriptions in at most [space] characters together, the longest are shortened first. */
    private fun descriptions(panels: List<TicketService.Panel>, space: Int, maxEach: Int = Int.MAX_VALUE): List<String> {
        val texts = panels.map { shorten(it.description, maxEach) }
        // The longest possible length of a description, by halving the range.
        var fits = 0
        var tooLong = (texts.maxOfOrNull { it.length } ?: 0) + 1
        while (tooLong - fits > 1) {
            val middle = (fits + tooLong) / 2
            if (texts.sumOf { minOf(it.length, middle) } <= space) fits = middle else tooLong = middle
        }
        // A few letters of each would not help anybody.
        val isCut = texts.any { it.length > fits }
        return texts.map { shorten(it, if (isCut && fits < MIN_DESCRIPTION) 0 else fits) }
    }

    /**
     * Added: the panels as fields of an embed, the only thing Discord shows in columns. This cannot be
     * combined with the components of the other layouts, so it is another kind of message.
     */
    private fun columns(
        multi: TicketService.MultiPanel, panels: List<TicketService.Panel>, rows: List<List<ActionRowChildComponent>>
    ): MessageCreateData {
        val used = multi.title.length + multi.description.length
        fun spaceBeside(names: List<String>) = MessageEmbed.EMBED_MAX_LENGTH_BOT - used - names.sumOf { it.length }
        // Only shortened if all titles are very long and have an emoji of a server. An empty field needs one character.
        val names = panels.map(::titleOf).takeIf { spaceBeside(it) >= panels.size } ?: panels.map { shorten(it.title, MAX_SHORT_TITLE) }
        val values = descriptions(panels, spaceBeside(names) - panels.size, MessageEmbed.VALUE_MAX_LENGTH)

        val embed = EmbedBuilder()
            .setColor(multi.accentColor?.let { Color(it) } ?: BLUE)
            .setTitle(multi.title)
            .setDescription(multi.description)
            // Embeds allow slightly shorter links.
            .setImage(multi.imageUrl?.takeIf { it.length <= MessageEmbed.URL_MAX_LENGTH })
        names.zip(values) { name, value -> embed.addField(name, value.ifEmpty { EmbedBuilder.ZERO_WIDTH_SPACE }, true) }
        return MessageCreateBuilder().setEmbeds(embed.build()).setComponents(rows.map { ActionRow.of(it) }).build()
    }

    /** Added: one line for the select menu, which shows no formatting. */
    fun optionDescription(panel: TicketService.Panel): String? =
        shorten(
            MarkdownSanitizer.sanitize(panel.description).replace(Regex("\\s+"), " ").trim(), SelectOption.DESCRIPTION_MAX_LENGTH
        ).ifEmpty { null }

    private fun shorten(text: String, maxLength: Int): String = when {
        text.length <= maxLength -> text
        maxLength == 0 -> ""
        else -> {
            val cut = text.take(maxLength - 1)
            // Not in the middle of an emoji.
            (if (cut.lastOrNull()?.isHighSurrogate() == true) cut.dropLast(1) else cut).trimEnd() + "…"
        }
    }

    private fun panelText(title: String, description: String) = "### $title\n$description"

    /** Added: color and image can be chosen. */
    private fun panelMessage(
        title: String, description: String, color: Int?, imageUrl: String?, rows: List<List<ActionRowChildComponent>>,
        // Changed: components, as buttons can be next to the texts.
        list: List<ContainerChildComponent> = emptyList()
    ): MessageCreateData = MessageCreate(useComponentsV2 = true) {
        container {
            accentColor = color?.let { Color(it) } ?: BLUE
            text(panelText(title, description))
            if (imageUrl != null) components += MediaGallery.of(MediaGalleryItem.fromUrl(imageUrl))
            if (list.isNotEmpty()) {
                separator()
                components += list
                if (rows.isNotEmpty()) separator()
            }
            rows.forEach { actionRow(it) }
        }
    }

    /**
     * Added: what the button of each panel says in a message with several ones. Labels like "Open a
     * ticket" are often the same, those are replaced by the title of the panel.
     */
    fun buttonLabels(panels: List<TicketService.Panel>): List<String> = panels.map { panel ->
        val isUnique = panels.count { it.buttonLabel.equals(panel.buttonLabel, ignoreCase = true) } == 1
        if (isUnique) panel.buttonLabel else panel.title.take(Button.LABEL_MAX_LENGTH)
    }

    /** First message of a ticket. [pingRoles] adds the team roles, which adds their members to a thread. */
    fun opened(
        ticket: TicketService.Ticket,
        welcome: String?,
        pingRoles: Boolean,
        buttons: List<ActionRowChildComponent>,
        texts: Texts
    ): MessageCreateData {
        val mentions = listOf("<@${ticket.openerId}>") +
            if (pingRoles) ticket.teamRoleIds.map { "<@&$it>" } else emptyList()
        val text = welcome ?: texts["ticket.welcome"]
        return message(GREEN, "### ${ticket.panelTitle} · ${texts["field.ticket"]} #${ticket.id}\n$text", buttons, mentions.joinToString(" "))
    }

    fun answers(answers: List<Pair<String, String>>): MessageCreateData =
        message(GREY, answers.joinToString("\n\n") { (question, answer) -> "**$question**\n$answer" })

    /** Tells the team about a new thread. */
    fun teamNotice(ticket: TicketService.Ticket, button: ActionRowChildComponent, texts: Texts): MessageCreateData = message(
        GREEN,
        texts[
            "ticket.team_notice",
            "id" to ticket.id, "panel" to ticket.panelTitle, "user" to "<@${ticket.openerId}>", "channel" to "<#${ticket.channelId}>"
        ],
        listOf(button)
    )

    /** Added: the message a ticket was opened from. It is quoted, as it may be deleted later. */
    fun source(source: TicketManager.Source, texts: Texts): MessageCreateData {
        val text = source.content.take(MAX_SOURCE_LENGTH).lines().joinToString("\n") { "> $it" }
        val files = source.attachments.take(MAX_SOURCE_FILES).joinToString("\n") { "📎 $it" }
        return message(
            GREY,
            listOf(texts["ticket.source", "user" to "<@${source.authorId}>", "link" to source.url], text, files)
                .filter { it.isNotBlank() && it != "> " }.joinToString("\n")
        )
    }

    /** Added: for tickets opened while nobody is there. */
    fun outsideHours(opensAt: Long, texts: Texts): MessageCreateData = message(
        GREY, texts["ticket.outside_hours", "time" to "<t:$opensAt:F> (<t:$opensAt:R>)"]
    )

    /** Added: nobody answered the team for some time. */
    fun closeWarning(ticket: TicketService.Ticket, texts: Texts): MessageCreateData = message(
        BLUE, texts["ticket.close_warning"],
        above = "<@${ticket.openerId}>"
    )

    /** Added: sent by DM after the ticket was closed. */
    fun ratingRequest(
        guildName: String, ticket: TicketService.Ticket, buttons: List<ActionRowChildComponent>, texts: Texts
    ): MessageCreateData =
        message(
            BLUE,
            texts["ticket.rating_request", "id" to ticket.id, "panel" to ticket.panelTitle, "server" to guildName],
            buttons
        )

    fun rated(stars: Int, texts: Texts): MessageCreateData = message(GREEN, "${"⭐".repeat(stars)}\n${texts["ticket.rated"]}")

    fun closeRequest(ticket: TicketService.Ticket, buttons: List<ActionRowChildComponent>, texts: Texts): MessageCreateData =
        message(BLUE, texts["ticket.close_request"], buttons, "<@${ticket.openerId}>")

    fun notice(text: String): MessageCreateData = message(GREY, text)

    private fun message(
        color: Color,
        text: String,
        buttons: List<ActionRowChildComponent> = emptyList(),
        above: String? = null
    ): MessageCreateData = MessageCreate(useComponentsV2 = true) {
        if (above != null) text(above)
        container {
            accentColor = color
            text(text)
            if (buttons.isNotEmpty()) actionRow(buttons)
        }
    }
}
