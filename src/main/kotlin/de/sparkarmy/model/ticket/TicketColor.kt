package de.sparkarmy.model.ticket

import net.dv8tion.jda.api.components.buttons.ButtonStyle

/** Added: colors Discord offers for the button of a panel. The ordinals are stored, so new ones go last. */
// Changed: English like all commands, the German names are in Commands_de.json.
enum class TicketColor(val displayName: String, val style: ButtonStyle) {
    BLUE("Blue", ButtonStyle.PRIMARY),
    GREY("Grey", ButtonStyle.SECONDARY),
    GREEN("Green", ButtonStyle.SUCCESS),
    RED("Red", ButtonStyle.DANGER)
}
