package de.sparkarmy.model

/**
 * Type of a guild log channel. Determines which kind of notifications are posted
 * to the channel. Persisted as the ordinal value (smallint) in `glc_type`, so new ones go last.
 */
enum class LogChannelType {
    /** Changes of the server, its channels and roles. */
    GENERAL,
    MODERATION,
    GDPR,
    // Added: messages and reactions.
    MESSAGE,
    // Added: name changes of members.
    USER,
    // Added: tickets and their panels.
    TICKET;
}
