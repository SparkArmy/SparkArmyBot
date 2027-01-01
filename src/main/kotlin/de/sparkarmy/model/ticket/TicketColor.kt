package de.sparkarmy.model.ticket

import net.dv8tion.jda.api.components.buttons.ButtonStyle

/** Added: colors Discord offers for the button of a panel. The ordinals are stored, so new ones go last. */
enum class TicketColor(val displayName: String, val style: ButtonStyle) {
    BLUE("Blau", ButtonStyle.PRIMARY),
    GREY("Grau", ButtonStyle.SECONDARY),
    GREEN("Grün", ButtonStyle.SUCCESS),
    RED("Rot", ButtonStyle.DANGER)
}
