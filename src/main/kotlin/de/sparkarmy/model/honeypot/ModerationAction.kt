package de.sparkarmy.model.honeypot

/**
 * Defines the type of moderation action recorded in the moderation log.
 *
 * Each constant maps to an ordinal value (0-based) that is stored in the database
 * column `ml_action_type` via Exposed's `enumeration()` function.
 *
 * This enum is used for both honeypot-triggered actions and manual moderation actions
 * detected through the audit log listener.
 */
enum class ModerationAction(val dbValue: Int) {
    BAN(0),
    UNBAN(1),
    TIMEOUT(2),
    KICK(3),
    ROLE_ADD(4),
    ROLE_REMOVE(5),
    HONEYPOT_ROLE(6),
    SPY_ROLE(7),
    UNDERCOVER_ROLE(8),
    LOG_ONLY(9),
    // Added: /punishment. New constants only at the end, the ordinals are stored.
    WARN(10),
    MUTE(11),
    TEMPBAN(12),
    // Added: a timeout was removed by hand.
    TIMEOUT_REMOVE(13),
    // Added: banned and unbanned right away, so like a kick nothing stays in force.
    SOFTBAN(14);

    /** Added: name in command options, e.g. "Role add". */
    val choiceName: String get() = name.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}
