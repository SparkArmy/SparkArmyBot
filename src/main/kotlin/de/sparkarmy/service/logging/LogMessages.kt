package de.sparkarmy.service.logging

import de.sparkarmy.model.DeletedUser
import de.sparkarmy.model.feedback.FeedbackStatus
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.language.Texts
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.utils.TimeFormat
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.awt.Color
import java.time.Instant
import java.time.temporal.TemporalAccessor

/**
 * Builds the messages for log channels as Components v2 containers.
 * Changed: in the language of the server, see [Texts]. Titles and names of fields are keys there.
 */
class LogMessages(private val texts: Texts) {

    /** A member wrote into a catch zone. */
    fun catchZoneHit(
        userId: Long,
        channelId: Long,
        action: ModerationAction,
        roleId: Long?,
        durationMinutes: Long?,
        reason: String?,
        // Added: the button for bans, and who used it.
        executedAt: Instant = Instant.now(),
        unbanButton: ActionRowChildComponent? = null,
        unbannedBy: Long? = null
    ): MessageCreateData = message(
        "catch_zone_hit", RED,
        "user" to user(userId),
        "channel" to "<#$channelId>",
        "action" to label(action),
        "role" to roleId?.let { "<@&$it>" },
        "duration" to durationMinutes?.let(::duration),
        "reason" to reason?.let { userText(it) },
        "time" to time(executedAt),
        "unbanned_by" to unbannedBy?.let(::user),
        buttons = listOfNotNull(unbanButton)
    )

    /** Added: tells a member why the catch zone punished them. [inviteLink] is for rejoining. */
    fun catchZoneDm(
        guildName: String,
        action: ModerationAction,
        durationMinutes: Long?,
        reason: String?,
        inviteLink: String?
    ): MessageCreateData = message(
        "catch_zone_dm", ORANGE,
        "server" to userText(guildName),
        "consequence" to label(action),
        "duration" to durationMinutes?.let(::duration),
        "reason" to reason?.let { userText(it) },
        footer = texts["log.catch_zone_dm_footer"],
        buttons = listOfNotNull(inviteLink?.let { Button.link(it, texts["button.rejoin"]) })
    )

    /** A moderation action from Discord's audit log. Role changes list all roles of the entry. */
    fun moderationAction(
        action: ModerationAction?,
        targetUserId: Long,
        executorUserId: Long?,
        addedRoleIds: List<Long>,
        removedRoleIds: List<Long>,
        durationMinutes: Long?,
        reason: String?,
        executedAt: TemporalAccessor
    ): MessageCreateData = message(
        // Null stands for a role change, which can add and remove roles at once.
        action?.let { "action_${it.name.lowercase()}" } ?: "roles_changed", ORANGE,
        "user" to user(targetUserId),
        "executed_by" to (executorUserId?.let(::user) ?: texts["log.unknown"]),
        "added" to roles(addedRoleIds),
        "removed" to roles(removedRoleIds),
        "duration" to durationMinutes?.let(::duration),
        "reason" to reason?.let { userText(it) },
        "time" to time(executedAt)
    )

    /**
     * A user asked for the deletion of their data. Changed: both decisions finish the request.
     * Changed: decided with [buttons], the commands are only mentioned as an alternative.
     * Changed: [userId] is null in public channels, where the user must not be named.
     */
    fun gdprRequest(
        userId: Long?,
        requestId: Long,
        requestedAt: Instant,
        buttons: List<ActionRowChildComponent> = emptyList()
    ): MessageCreateData = message(
        "gdpr_request", BLUE,
        "user" to userId?.let(::user),
        "request_id" to "#$requestId",
        "time" to time(requestedAt),
        footer = texts[if (userId == null) "log.gdpr_footer_public" else "log.gdpr_footer", "id" to requestId],
        buttons = buttons
    )

    /** Added: replaces [gdprRequest] once the request is closed. */
    fun gdprRequestClosed(
        userId: Long?,
        requestId: Long,
        requestedAt: Instant,
        approved: Boolean
    ): MessageCreateData = message(
        "gdpr_closed", if (approved) GREEN else GREY,
        "user" to userId?.let(::user),
        "request_id" to "#$requestId",
        "time" to time(requestedAt),
        "status" to texts[if (approved) "log.gdpr_closed_approved" else "log.gdpr_closed_rejected"]
    )

    /**
     * Added: a deletion request was decided and is closed. Deliberately does not take the requester,
     * who must not be named. [adminId] is null if the admin must not be named either.
     * Changed: mentions if the requester could not be informed by DM.
     */
    fun gdprOutcome(
        requestId: Long,
        approved: Boolean,
        adminId: Long?,
        requesterInformed: Boolean
    ): MessageCreateData = message(
        "gdpr_outcome", if (approved) GREEN else GREY,
        "request_id" to "#$requestId",
        "result" to texts[if (approved) "log.gdpr_result_approved" else "log.gdpr_result_rejected"],
        "processed_by" to adminId?.let(::user),
        "notice" to texts["log.gdpr_not_informed"].takeUnless { requesterInformed },
        "time" to time(Instant.now())
    )

    /** Added: what happened to a punishment. */
    enum class PunishmentEvent(internal val color: Color) {
        ISSUED(ORANGE),
        FORGIVEN(GREEN),
        DELETED(GREY),
        EXPIRED(GREY)
    }

    /** Added: a punishment by the bot. [moderatorId] is null if the bot acted on its own. */
    fun punishment(
        event: PunishmentEvent,
        punishmentId: Long,
        action: ModerationAction,
        targetUserId: Long,
        moderatorId: Long?,
        durationMinutes: Long?,
        channelId: Long?,
        reason: String?
    ): MessageCreateData = message(
        "punishment_${event.name.lowercase()}", event.color,
        "id" to "#$punishmentId",
        "type" to label(action),
        "user" to user(targetUserId),
        "executed_by" to (moderatorId?.let(::user) ?: texts["log.automatic"]),
        "duration" to durationMinutes?.let(::duration),
        "channel" to channelId?.let { "<#$it>" },
        "reason" to reason?.let { userText(it) },
        "time" to time(Instant.now())
    )

    /** Added: DM to a punished user, with a button to appeal if the server accepts appeals. */
    fun punishmentDm(
        guildName: String,
        punishmentId: Long,
        action: ModerationAction,
        executedAt: Long,
        durationMinutes: Long?,
        expiresAt: Long?,
        reason: String,
        appealButton: ActionRowChildComponent?
    ): MessageCreateData = message(
        "punishment_dm", ORANGE,
        "server" to userText(guildName),
        "punishment" to "${label(action)} (#$punishmentId)",
        "time" to time(Instant.ofEpochMilli(executedAt)),
        "duration" to durationMinutes?.let(::duration),
        "ends" to expiresAt?.let { time(Instant.ofEpochMilli(it)) },
        "reason" to userText(reason),
        // Changed: behind a link the bot does not know which punishment is meant.
        footer = when {
            appealButton == null -> null
            (appealButton as? Button)?.url != null ->
                texts["log.appeal_link_footer", "id" to punishmentId]
            else -> texts["log.appeal_footer"]
        },
        buttons = listOfNotNull(appealButton)
    )

    /** Added: a punished user appealed. */
    fun appeal(
        punishmentId: Long,
        userId: Long,
        action: ModerationAction,
        executedAt: Long,
        reason: String?,
        text: String
    ): MessageCreateData = message(
        "appeal", BLUE,
        "user" to user(userId),
        "punishment" to "${label(action)} (#$punishmentId)",
        "issued" to time(Instant.ofEpochMilli(executedAt)),
        "punishment_reason" to reason?.let { userText(it) },
        "appeal" to userText(text),
        footer = texts["log.appeal_forgive_footer", "user" to userId]
    )

    /**
     * Added: [oldText] is null if the message was not known, e.g. as it is older than the bot's
     * start. Without [newText] the bot may not read message contents, and both are left out.
     */
    fun messageEdited(
        authorId: Long, channelId: Long, link: String, oldText: String?, newText: String?
    ): MessageCreateData = message(
        "message_edited", ORANGE,
        "user" to user(authorId),
        "channel" to "<#$channelId>",
        // Shorter, as escaping can double the length and there are two texts.
        "before" to newText?.let {
            if (oldText == null) texts["log.not_known"] else userText(oldText, MAX_EDIT_LENGTH) ?: texts["log.no_text"]
        },
        "after" to newText?.let { userText(it, MAX_EDIT_LENGTH) ?: texts["log.no_text"] },
        "message" to link,
        "time" to time(Instant.now())
    )

    /** Added: [entry] is null if the message was not known, Discord only tells its id. */
    fun messageDeleted(entry: MessageCache.Entry?, channelId: Long): MessageCreateData = message(
        "message_deleted", RED,
        "user" to (entry?.authorId?.let(::user) ?: texts["log.not_known"]),
        "channel" to "<#$channelId>",
        "text" to entry?.text?.let { userText(it) },
        "attachments" to entry?.let { files(it.attachments) },
        "time" to time(Instant.now())
    )

    /** Added: several messages deleted at once, with an excerpt of the [known] ones. */
    fun messagesDeleted(count: Int, known: List<MessageCache.Entry>, channelId: Long): MessageCreateData = message(
        "messages_deleted", RED,
        "count" to "$count",
        "channel" to "<#$channelId>",
        "excerpt" to known.take(MAX_EXCERPTS)
            .joinToString("") { entry ->
                val text = entry.text?.let { ": " + (userText(it, MAX_EXCERPT_LENGTH) ?: texts["log.no_text"]) }
                "\n<@${entry.authorId}>${text.orEmpty()}"
            }
            .ifEmpty { null },
        "time" to time(Instant.now())
    )

    /** Added: a member added or removed a reaction. */
    fun reaction(added: Boolean, userId: Long, channelId: Long, link: String, emoji: String): MessageCreateData = message(
        if (added) "reaction_added" else "reaction_removed", if (added) GREEN else GREY,
        "user" to user(userId),
        "channel" to "<#$channelId>",
        "emoji" to emoji,
        "message" to link,
        "time" to time(Instant.now())
    )

    /** Added: a moderator removed all reactions of a message, or all with one [emoji]. */
    fun reactionsCleared(channelId: Long, link: String, emoji: String?): MessageCreateData = message(
        "reactions_cleared", GREY,
        "channel" to "<#$channelId>",
        "emoji" to emoji,
        "message" to link,
        "time" to time(Instant.now())
    )

    /** Added: [kind] is "nickname", "username" or "display_name". Null means that there is none. */
    fun nameChanged(kind: String, userId: Long, old: String?, new: String?): MessageCreateData = message(
        "${kind}_changed", BLUE,
        "user" to user(userId),
        "before" to (old?.let { userText(it) } ?: texts["log.no_name"]),
        "after" to (new?.let { userText(it) } ?: texts["log.no_name"]),
        "time" to time(Instant.now())
    )

    /** Added: a change of the server, a channel or a role. The values of [fields] must be escaped. */
    fun serverChange(
        title: String,
        fields: List<Pair<String, String?>>,
        executorUserId: Long?,
        reason: String?,
        executedAt: TemporalAccessor
    ): MessageCreateData = message(
        title, BLUE,
        *fields.toTypedArray(),
        "executed_by" to (executorUserId?.let(::user) ?: texts["log.unknown"]),
        "reason" to reason?.let { userText(it, MAX_REASON_LENGTH) },
        "time" to time(executedAt)
    )

    private fun files(names: List<String>): String? =
        names.takeIf { it.isNotEmpty() }?.let { userText(it.joinToString(", "), MAX_REASON_LENGTH) }

    /** Added: what happened to a ticket. */
    enum class TicketEvent(internal val color: Color) {
        OPENED(GREEN),
        CLAIMED(BLUE),
        ASSIGNED(BLUE),
        RELEASED(GREY),
        MEMBER_ADDED(BLUE),
        MEMBER_REMOVED(GREY),
        CLOSED(ORANGE),
        REOPENED(GREEN),
        // Added: the opener answered how satisfied they were.
        RATED(BLUE)
    }

    /** Added: [targetId] is whoever the ticket was assigned to, or who was added or removed. */
    fun ticket(
        event: TicketEvent,
        ticketId: Long,
        panelTitle: String,
        channelId: Long?,
        openerId: Long?,
        // Changed: null if the bot closed the ticket on its own.
        userId: Long?,
        targetId: Long?,
        reason: String?,
        stars: Int? = null
    ): MessageCreateData = message(
        "ticket_${event.name.lowercase()}", event.color,
        "ticket" to "#$ticketId",
        "panel" to userText(panelTitle),
        "channel" to channelId?.let { "<#$it>" },
        "created_by" to openerId?.let(::user),
        "executed_by" to (userId?.let(::user) ?: texts["log.automatic"]),
        "concerns" to targetId?.let(::user),
        "rating" to stars?.let { texts["log.stars", "symbols" to "⭐".repeat(it), "stars" to it] },
        "reason" to reason?.let { userText(it) },
        "time" to time(Instant.now()),
        footer = texts["log.ticket_reopen_footer", "id" to ticketId].takeIf { event == TicketEvent.CLOSED }
    )

    /** Added: an admin created, changed or deleted a ticket panel. [changes] are keys of settings. */
    fun ticketPanel(
        title: String,
        panelId: Long,
        panelTitle: String,
        userId: Long,
        teamRoleIds: Set<Long>,
        changes: List<String>
    ): MessageCreateData = message(
        title, BLUE,
        "panel" to "#$panelId ${userText(panelTitle).orEmpty()}",
        "executed_by" to user(userId),
        "changed" to changes.joinToString(", ") { texts["setting.$it"] }.ifEmpty { null },
        "team_roles" to roles(teamRoleIds.toList()),
        "time" to time(Instant.now())
    )

    /** Added: an admin created, changed or deleted a notification. */
    fun notification(
        title: String,
        id: Long,
        platform: String,
        sourceName: String,
        channelId: Long,
        roleId: Long?,
        userId: Long
    ): MessageCreateData = message(
        title, BLUE,
        "id" to "#$id",
        "source" to "$platform: ${userText(sourceName)}",
        "channel" to "<#$channelId>",
        "role" to roleId?.let { "<@&$it>" },
        "executed_by" to user(userId),
        "time" to time(Instant.now())
    )

    /** Added: [channelId] is null if feedback of this category is not possible any more. */
    fun feedbackChannel(category: String, channelId: Long?, roleId: Long?, userId: Long): MessageCreateData = message(
        if (channelId == null) "feedback_channel_removed" else "feedback_channel_set", BLUE,
        "category" to category,
        "channel" to channelId?.let { "<#$it>" },
        "team_role" to roleId?.let { "<@&$it>" },
        "executed_by" to user(userId),
        "time" to time(Instant.now())
    )

    /** Added: without the text, which can be erased in the feedback channel but not here. */
    fun feedbackCreated(id: Long, category: String, userId: Long, link: String): MessageCreateData = message(
        "feedback_created", GREEN,
        "id" to "#$id",
        "category" to category,
        "user" to user(userId),
        "message" to link,
        "time" to time(Instant.now())
    )

    /** Added: the team decided about feedback. */
    fun feedbackStatus(id: Long, status: FeedbackStatus, comment: String?, userId: Long, link: String?): MessageCreateData = message(
        "feedback_status", BLUE,
        "id" to "#$id",
        "status" to texts["feedback_status.${status.name.lowercase()}"],
        "answer" to comment?.let { userText(it) },
        "executed_by" to user(userId),
        "message" to link,
        "time" to time(Instant.now())
    )

    /** Added: a channel was archived or restored, or the category changed. [fields] are already escaped. */
    fun archive(title: String, userId: Long, vararg fields: Pair<String, String?>): MessageCreateData = message(
        title, BLUE, *fields,
        "executed_by" to user(userId),
        "time" to time(Instant.now())
    )

    /** Added: messages were deleted by /clean, or a schedule for it changed. [userId] is null for schedules. */
    fun clean(title: String, userId: Long?, vararg fields: Pair<String, String?>): MessageCreateData = message(
        title, BLUE, *fields,
        "executed_by" to userId?.let(::user),
        "time" to time(Instant.now())
    )

    /** Added: the word filter was changed. [fields] are already escaped. */
    fun wordFilter(title: String, userId: Long, vararg fields: Pair<String, String?>): MessageCreateData = message(
        title, BLUE, *fields,
        "executed_by" to user(userId),
        "time" to time(Instant.now())
    )

    /** Added: features were turned on or off with /features. */
    fun features(enabled: List<String>, disabled: List<String>, userId: Long): MessageCreateData = message(
        "features_changed", BLUE,
        "enabled" to enabled.joinToString(", ").ifEmpty { null },
        "disabled" to disabled.joinToString(", ").ifEmpty { null },
        "executed_by" to user(userId),
        "time" to time(Instant.now())
    )

    /** Added: see /language. */
    fun language(name: String, userId: Long): MessageCreateData = message(
        "language_changed", BLUE,
        "language" to name,
        "executed_by" to user(userId),
        "time" to time(Instant.now())
    )

    /** [count] messages were not posted because too many arrived at once. */
    fun dropped(count: Int): MessageCreateData = message(
        "dropped", GREY,
        "count" to "$count",
        "notice" to texts["log.dropped"]
    )

    /** Fields without a value are left out. */
    private fun message(
        title: String,
        color: Color,
        vararg fields: Pair<String, String?>,
        footer: String? = null,
        buttons: List<ActionRowChildComponent> = emptyList()
    ): MessageCreateData = MessageCreate(useComponentsV2 = true) {
        container {
            accentColor = color
            text("### ${texts["title.$title"]}")
            separator()
            text(fields.filter { it.second != null }.joinToString("\n") { (name, value) -> "**${texts["field.$name"]}:** $value" })
            if (footer != null) {
                separator()
                text(footer)
            }
            if (buttons.isNotEmpty()) actionRow(buttons)
        }
    }

    // The id is added because the mention is unreadable once the user left the server.
    // Changed: users whose data was erased cannot be mentioned.
    private fun user(id: Long) = if (id == DeletedUser.ID) texts["log.deleted_user"] else "<@$id> (`$id`)"

    private fun time(time: TemporalAccessor) = TimeFormat.DATE_TIME_SHORT.format(time)

    private fun roles(ids: List<Long>): String? {
        if (ids.isEmpty()) return null
        val shown = ids.take(MAX_ROLES).joinToString(", ") { "<@&$it>" }
        val hidden = ids.size - MAX_ROLES
        return if (hidden > 0) texts["log.more_roles", "roles" to shown, "count" to hidden] else shown
    }

    internal fun duration(minutes: Long): String {
        val parts = listOf(minutes / 1440 to "days", minutes / 60 % 24 to "hours", minutes % 60 to "minutes")
        return parts.filter { it.first > 0 }.ifEmpty { listOf(0L to "minutes") }
            .joinToString(" ") { (count, unit) -> texts["duration.$unit", "count" to count] }
    }

    private fun label(action: ModerationAction): String = texts["title.action_${action.name.lowercase()}"]

    companion object {
        private val RED = Color(0xE7, 0x4C, 0x3C)
        private val ORANGE = Color(0xE6, 0x7E, 0x22)
        private val BLUE = Color(0x34, 0x98, 0xDB)
        private val GREEN = Color(0x2E, 0xCC, 0x71)
        private val GREY = Color(0x95, 0xA5, 0xA6)

        // Discord allows 4000 characters per message, these limits keep every message well below.
        private const val MAX_VALUE_LENGTH = 1000
        private const val MAX_ROLES = 25
        // Added: for messages with several texts, each of which can double by escaping.
        private const val MAX_EDIT_LENGTH = 800
        private const val MAX_REASON_LENGTH = 400
        private const val MAX_EXCERPTS = 10
        private const val MAX_EXCERPT_LENGTH = 100

        /** Added: in the language of a server. */
        fun of(guildId: Long) = LogMessages(Texts.of(guildId))

        /** Text written by users: on one line, shortened, and without effect as markdown or mention. */
        internal fun userText(text: String, maxLength: Int = MAX_VALUE_LENGTH): String? {
            val line = text.replace(Regex("\\s+"), " ").trim()
            val short = if (line.length > maxLength) line.take(maxLength - 1) + "…" else line
            return short.replace(Regex("[\\\\*_~`|<\\[\\]]")) { "\\" + it.value }.ifEmpty { null }
        }
    }
}
