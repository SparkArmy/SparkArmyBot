package de.sparkarmy.jda.interaction.slash.ticket

import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleRules
import de.sparkarmy.model.ticket.MultiPanelLayout
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.ticket.TicketManager
import de.sparkarmy.service.ticket.TicketMessages
import de.sparkarmy.service.ticket.TicketService
import de.sparkarmy.service.ticket.TicketService.MultiPanel
import de.sparkarmy.service.ticket.TicketService.Panel
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.SelectMenus
import io.github.freya022.botcommands.api.core.service.annotations.BService
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild

/** Added: creates the buttons and menus of ticket panels and updates their messages. */
@BService
class TicketPanelPublisher(
    private val service: TicketService,
    private val ticketManager: TicketManager,
    private val buttons: Buttons,
    private val selectMenus: SelectMenus
) {

    /** Updates the message of [panel] and those of all multi panels with it. Returns false if its own failed. */
    suspend fun publish(guild: Guild, panel: Panel): Boolean {
        val published = ticketManager.publishPanel(guild, panel, openButton(panel, panel.buttonLabel))
        multiPanelsWith(panel).forEach { publish(guild, it) }
        return published
    }

    suspend fun publish(guild: Guild, multi: MultiPanel): Boolean {
        val panels = service.listPanels(guild.idLong).filter { it.id in multi.panelIds }
        if (panels.isEmpty()) return false
        // Added: with too many panels for it, the list is used.
        if (multi.layout == MultiPanelLayout.BESIDE && !multi.dropdown && panels.size <= TicketMessages.MAX_BESIDE) {
            // Each one has its own label here, as the title is next to it.
            val beside = panels.map { openButton(it, it.buttonLabel) }
            return ticketManager.publishMultiPanel(guild, multi, panels, emptyList(), beside)
        }
        val rows: List<List<ActionRowChildComponent>> = if (multi.dropdown) {
            listOf(listOf(selectMenus.stringSelectMenu().persistent {
                // Changed: with the description of the panel.
                panels.forEach {
                    val emoji = ReactionRoleRules.parseEmoji(it.options.emoji)
                    addOption(it.title, it.id.toString(), TicketMessages.optionDescription(it), emoji)
                }
                setPlaceholder(Texts.of(guild.idLong)["ticket.menu_placeholder"])
                bindTo(TICKET_MENU)
                noTimeout()
            }))
        } else {
            panels.zip(TicketMessages.buttonLabels(panels)) { panel, label -> openButton(panel, label) }.chunked(MAX_ROW_BUTTONS)
        }
        return ticketManager.publishMultiPanel(guild, multi, panels, rows)
    }

    suspend fun multiPanelsWith(panel: Panel): List<MultiPanel> =
        service.listMultiPanels(panel.guildId).filter { panel.id in it.panelIds }

    private suspend fun openButton(panel: Panel, label: String): Button =
        buttons.of(panel.options.color.style, label, ReactionRoleRules.parseEmoji(panel.options.emoji)).persistent {
            bindTo(TICKET_OPEN, panel.id)
            noTimeout()
        }

    private companion object {
        /** Limit of Discord. */
        const val MAX_ROW_BUTTONS = 5
    }
}
