package de.sparkarmy.jda.listener

import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.audit.ActionType
import net.dv8tion.jda.api.audit.AuditLogEntry
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.events.guild.GuildAuditLogEntryCreateEvent

/**
 * Added: posts changes of the server, its channels and roles to the GENERAL log channel.
 *
 * Uses the audit log rather than JDA's update events, because only it tells who made the change.
 */
@BService
class ServerLogListener(
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) {

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onAuditLogEntryCreate(event: GuildAuditLogEntryCreateEvent) {
        // Added: e.g. ticket channels, which have their own log.
        if (event.entry.userIdLong == event.jda.selfUser.idLong) return
        // First, as it needs no lookup and most entries are about something else.
        val change = describe(event.entry) ?: return
        val guild = event.guild
        val target = loggingService.getActiveChannels(guild.idLong)[LogChannelType.GENERAL]
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return

        logMessageSender.enqueue(
            listOf(target),
            LogMessages.serverChange(
                title = change.title,
                fields = change.fields,
                executorUserId = event.entry.userIdLong.takeIf { it != 0L },
                reason = event.entry.reason,
                executedAt = event.entry.timeCreated
            )
        )
    }

    /** Field values are already escaped. */
    internal data class Change(val title: String, val fields: List<Pair<String, String?>>)

    companion object {
        private val LABELS = mapOf(
            "name" to "Name",
            "topic" to "Thema",
            "nsfw" to "Altersbeschränkung",
            "rate_limit_per_user" to "Slowmode (Sekunden)",
            "bitrate" to "Bitrate",
            "user_limit" to "Benutzerlimit",
            "hoist" to "Getrennt anzeigen",
            "mentionable" to "Erwähnbar"
        )

        /** Returns null if [entry] is no change this log is about. */
        internal fun describe(entry: AuditLogEntry): Change? {
            val channel = "Kanal" to "<#${entry.targetIdLong}>"
            val role = "Rolle" to "<@&${entry.targetIdLong}>"
            return when (entry.type) {
                ActionType.GUILD_UPDATE -> {
                    val fields = listOfNotNull(
                        changed(entry, "name"),
                        ("Icon" to "geändert").takeIf { "icon_hash" in entry.changes }
                    )
                    if (fields.isEmpty()) null else Change("Server geändert", fields)
                }
                ActionType.CHANNEL_CREATE -> Change("Kanal erstellt", listOf(channel, "Name" to name(entry, old = false)))
                ActionType.CHANNEL_DELETE -> Change("Kanal gelöscht", listOf("Name" to name(entry, old = true)))
                ActionType.CHANNEL_UPDATE -> updated("Kanal geändert", channel, entry)
                ActionType.ROLE_CREATE -> Change("Rolle erstellt", listOf(role, "Name" to name(entry, old = false)))
                ActionType.ROLE_DELETE -> Change("Rolle gelöscht", listOf("Name" to name(entry, old = true)))
                ActionType.ROLE_UPDATE -> updated("Rolle geändert", role, entry)
                else -> null
            }
        }

        private fun updated(title: String, target: Pair<String, String?>, entry: AuditLogEntry): Change? {
            if (entry.changes.isEmpty()) return null
            val known = LABELS.keys.mapNotNull { changed(entry, it) }
            // E.g. colors, whose values are not readable.
            val others = entry.changes.keys.filter { it !in LABELS && it != "permissions" }
            return Change(
                title,
                listOf(target) + known + permissions(entry) +
                    ("Außerdem geändert" to others.joinToString(", ") { "`$it`" }.ifEmpty { null })
            )
        }

        private fun changed(entry: AuditLogEntry, key: String): Pair<String, String>? {
            val change = entry.changes[key] ?: return null
            val old = text(change.getOldValue<Any?>())
            val new = text(change.getNewValue<Any?>())
            return LABELS.getValue(key) to "$old → $new"
        }

        private fun name(entry: AuditLogEntry, old: Boolean): String? = entry.changes["name"]
            ?.let { if (old) it.getOldValue<Any?>() else it.getNewValue<Any?>() }
            ?.let(::text)

        private fun text(value: Any?): String = when (value) {
            null -> "–"
            true -> "ja"
            false -> "nein"
            else -> LogMessages.userText(value.toString(), MAX_VALUE) ?: "–"
        }

        /** The value is the number of all permissions, so only the difference is of interest. */
        private fun permissions(entry: AuditLogEntry): List<Pair<String, String?>> {
            val change = entry.changes["permissions"] ?: return emptyList()
            val old = Permission.getPermissions(change.getOldValue<Any?>()?.toString()?.toLongOrNull() ?: 0L)
            val new = Permission.getPermissions(change.getNewValue<Any?>()?.toString()?.toLongOrNull() ?: 0L)
            fun names(permissions: Set<Permission>) = permissions.joinToString(", ") { it.getName() }.ifEmpty { null }
            return listOf("Rechte vergeben" to names(new - old), "Rechte entzogen" to names(old - new))
        }

        // Channel topics have up to 1024 characters, and old and new one are shown.
        private const val MAX_VALUE = 300
    }
}
