package de.sparkarmy.jda.listener

import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.language.Texts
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
        val change = describe(event.entry, Texts.of(event.guild.idLong)) ?: return
        val guild = event.guild
        val target = loggingService.getActiveChannels(guild.idLong)[LogChannelType.GENERAL]
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return

        logMessageSender.enqueue(
            listOf(target),
            LogMessages.of(guild.idLong).serverChange(
                title = change.title,
                fields = change.fields,
                executorUserId = event.entry.userIdLong.takeIf { it != 0L },
                reason = event.entry.reason,
                executedAt = event.entry.timeCreated
            )
        )
    }

    /** Changed: [title] and the names of the [fields] are keys for [LogMessages]. Values are already escaped. */
    internal data class Change(val title: String, val fields: List<Pair<String, String?>>)

    companion object {
        private val LABELS = mapOf(
            "name" to "name",
            "topic" to "topic",
            "nsfw" to "nsfw",
            "rate_limit_per_user" to "slowmode",
            "bitrate" to "bitrate",
            "user_limit" to "user_limit",
            "hoist" to "hoist",
            "mentionable" to "mentionable"
        )

        /** Returns null if [entry] is no change this log is about. */
        internal fun describe(entry: AuditLogEntry, texts: Texts): Change? {
            val channel = "channel" to "<#${entry.targetIdLong}>"
            val role = "role" to "<@&${entry.targetIdLong}>"
            return when (entry.type) {
                ActionType.GUILD_UPDATE -> {
                    val fields = listOfNotNull(
                        changed(entry, "name", texts),
                        ("icon" to texts["log.changed"]).takeIf { "icon_hash" in entry.changes }
                    )
                    if (fields.isEmpty()) null else Change("server_changed", fields)
                }
                ActionType.CHANNEL_CREATE -> Change("channel_created", listOf(channel, "name" to name(entry, old = false, texts)))
                ActionType.CHANNEL_DELETE -> Change("channel_deleted", listOf("name" to name(entry, old = true, texts)))
                ActionType.CHANNEL_UPDATE -> updated("channel_changed", channel, entry, texts)
                ActionType.ROLE_CREATE -> Change("role_created", listOf(role, "name" to name(entry, old = false, texts)))
                ActionType.ROLE_DELETE -> Change("role_deleted", listOf("name" to name(entry, old = true, texts)))
                ActionType.ROLE_UPDATE -> updated("role_changed", role, entry, texts)
                else -> null
            }
        }

        private fun updated(title: String, target: Pair<String, String?>, entry: AuditLogEntry, texts: Texts): Change? {
            if (entry.changes.isEmpty()) return null
            val known = LABELS.keys.mapNotNull { changed(entry, it, texts) }
            // E.g. colors, whose values are not readable.
            val others = entry.changes.keys.filter { it !in LABELS && it != "permissions" }
            return Change(
                title,
                listOf(target) + known + permissions(entry) +
                    ("also_changed" to others.joinToString(", ") { "`$it`" }.ifEmpty { null })
            )
        }

        private fun changed(entry: AuditLogEntry, key: String, texts: Texts): Pair<String, String>? {
            val change = entry.changes[key] ?: return null
            val old = text(change.getOldValue<Any?>(), texts)
            val new = text(change.getNewValue<Any?>(), texts)
            return LABELS.getValue(key) to "$old → $new"
        }

        private fun name(entry: AuditLogEntry, old: Boolean, texts: Texts): String? = entry.changes["name"]
            ?.let { if (old) it.getOldValue<Any?>() else it.getNewValue<Any?>() }
            ?.let { text(it, texts) }

        private fun text(value: Any?, texts: Texts): String = when (value) {
            null -> "–"
            true -> texts["log.yes"]
            false -> texts["log.no"]
            else -> LogMessages.userText(value.toString(), MAX_VALUE) ?: "–"
        }

        /** The value is the number of all permissions, so only the difference is of interest. */
        private fun permissions(entry: AuditLogEntry): List<Pair<String, String?>> {
            val change = entry.changes["permissions"] ?: return emptyList()
            val old = Permission.getPermissions(change.getOldValue<Any?>()?.toString()?.toLongOrNull() ?: 0L)
            val new = Permission.getPermissions(change.getNewValue<Any?>()?.toString()?.toLongOrNull() ?: 0L)
            fun names(permissions: Set<Permission>) = permissions.joinToString(", ") { it.getName() }.ifEmpty { null }
            return listOf("permissions_granted" to names(new - old), "permissions_revoked" to names(old - new))
        }

        // Channel topics have up to 1024 characters, and old and new one are shown.
        private const val MAX_VALUE = 300
    }
}
