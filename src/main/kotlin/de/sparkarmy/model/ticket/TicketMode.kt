package de.sparkarmy.model.ticket

/** Added: where the tickets of a panel are held. The ordinals are stored, so new ones go last. */
enum class TicketMode {
    /** Private thread below the panel. */
    THREAD,

    /** Own text channel. */
    CHANNEL
}
