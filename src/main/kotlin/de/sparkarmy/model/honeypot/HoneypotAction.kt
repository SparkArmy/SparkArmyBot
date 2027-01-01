package de.sparkarmy.model.honeypot

/**
 * Defines the automated action to execute when a user interacts with a honeypot channel.
 *
 * Each constant maps to an ordinal value (0-based) that is stored in the database
 * column `hpc_action_type` via Exposed's `enumeration()` function, which persists
 * enums as their ordinal index in an INTEGER column.
 *
 * Changing the order of constants requires a data migration because existing rows
 * reference the ordinal position.
 */
enum class HoneypotAction(val dbValue: Int) {
    /** Ban the user from the guild */
    BAN(0),
    /**
     * Unban a previously banned user.
     * No longer offered or executed (whoever writes into a honeypot is not banned);
     * kept only because the following ordinals are stored in the database.
     */
    UNBAN(1),
    /** Timeout (mute) the user for a configurable duration */
    TIMEOUT(2),
    /** Kick the user from the guild */
    KICK(3),
    /** Assign a specific role to the user */
    ROLE_ASSIGN(4),
    /** Assign a "spy"/undercover role to the user */
    SPY_ROLE(5),
    /** Assign an undercover role to the user */
    UNDERCOVER_ROLE(6),
    /** Only log the interaction without taking any action */
    LOG_ONLY(7),
    /** Added: ban the user to delete their recent messages everywhere, and unban them right away */
    SOFTBAN(8);
}
