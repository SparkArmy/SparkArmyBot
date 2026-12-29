package de.sparkarmy.model.honeypot

/**
 * Defines the source of a moderation log entry.
 *
 * Each constant maps to an ordinal value (0-based) that is stored in the database
 * column `ml_source` via Exposed's `enumeration()` function.
 *
 * - COMMAND: Action initiated by an administrator via a slash command.
 * - HONEYPOT: Action triggered automatically by the honeypot monitoring listener.
 * - AUDIT_LOG: Action detected via the GuildAuditLogEntryCreateEvent (manual action on Discord UI).
 */
enum class LogSource(val dbValue: Int) {
    COMMAND(0),
    HONEYPOT(1),
    AUDIT_LOG(2);
}
