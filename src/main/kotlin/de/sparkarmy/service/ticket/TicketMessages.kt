package de.sparkarmy.service.ticket

import de.sparkarmy.service.language.Texts
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.mediagallery.MediaGallery
import net.dv8tion.jda.api.components.mediagallery.MediaGalleryItem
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

    private val BLUE = Color(0x34, 0x98, 0xDB)
    private val GREEN = Color(0x2E, 0xCC, 0x71)
    private val GREY = Color(0x95, 0xA5, 0xA6)

    fun panel(panel: TicketService.Panel, button: ActionRowChildComponent): MessageCreateData =
        panelMessage(panel.title, panel.description, panel.accentColor, panel.imageUrl, listOf(listOf(button)))

    /** Added: several panels in one message. [rows] are the rows of buttons, or a single select menu. */
    fun multiPanel(multi: TicketService.MultiPanel, rows: List<List<ActionRowChildComponent>>): MessageCreateData =
        panelMessage(multi.title, multi.description, multi.accentColor, multi.imageUrl, rows)

    /** Added: color and image can be chosen. */
    private fun panelMessage(
        title: String, description: String, color: Int?, imageUrl: String?, rows: List<List<ActionRowChildComponent>>
    ): MessageCreateData = MessageCreate(useComponentsV2 = true) {
        container {
            accentColor = color?.let { Color(it) } ?: BLUE
            text("### $title\n$description")
            if (imageUrl != null) components += MediaGallery.of(MediaGalleryItem.fromUrl(imageUrl))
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
