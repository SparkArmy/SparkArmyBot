package de.sparkarmy.service.logging

import de.sparkarmy.model.DeletedUser
import de.sparkarmy.model.honeypot.ModerationAction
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
 * Log texts are always German, unlike the localized command replies.
 */
object LogMessages {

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
        "Catch-Zone ausgelöst", RED,
        "Benutzer" to user(userId),
        "Kanal" to "<#$channelId>",
        "Aktion" to label(action),
        "Rolle" to roleId?.let { "<@&$it>" },
        "Dauer" to durationMinutes?.let(::duration),
        "Grund" to reason?.let { userText(it) },
        "Zeit" to time(executedAt),
        "Entbannt von" to unbannedBy?.let(::user),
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
        "Du hast in eine Catch-Zone geschrieben", ORANGE,
        "Server" to userText(guildName),
        "Folge" to label(action),
        "Dauer" to durationMinutes?.let(::duration),
        "Grund" to reason?.let { userText(it) },
        footer = "In diesem Kanal darf niemand schreiben, er dient zum Erkennen von Spam.\n" +
            "**Du warst das nicht?** Dann hat vermutlich jemand anderes Zugriff auf dein Konto. Ändere dein " +
            "Passwort, das meldet alle Geräte ab, und schalte die Zwei-Faktor-Authentifizierung ein.",
        buttons = listOfNotNull(inviteLink?.let { Button.link(it, "Wieder beitreten") })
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
        action?.let(::label) ?: "Rollen geändert", ORANGE,
        "Benutzer" to user(targetUserId),
        "Ausgeführt von" to (executorUserId?.let(::user) ?: "Unbekannt"),
        "Hinzugefügt" to roles(addedRoleIds),
        "Entfernt" to roles(removedRoleIds),
        "Dauer" to durationMinutes?.let(::duration),
        "Grund" to reason?.let { userText(it) },
        "Zeit" to time(executedAt)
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
        "Neue DSGVO / GDPR Löschanfrage", BLUE,
        "Benutzer" to userId?.let(::user),
        "Anfrage-ID" to "#$requestId",
        "Zeit" to time(requestedAt),
        footer = "Annehmen löscht die Daten endgültig.\n" +
            (if (userId == null) "Dieser Kanal ist öffentlich. Von wem die Anfrage ist, zeigt `/gdpr list`.\n" else "") +
            "-# Alternativ: `/gdpr approve $requestId` oder `/gdpr reject $requestId`",
        buttons = buttons
    )

    /** Added: replaces [gdprRequest] once the request is closed. */
    fun gdprRequestClosed(
        userId: Long?,
        requestId: Long,
        requestedAt: Instant,
        approved: Boolean
    ): MessageCreateData = message(
        "DSGVO / GDPR Löschanfrage", if (approved) GREEN else GREY,
        "Benutzer" to userId?.let(::user),
        "Anfrage-ID" to "#$requestId",
        "Zeit" to time(requestedAt),
        "Status" to if (approved) "Angenommen und abgeschlossen" else "Abgelehnt und abgeschlossen"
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
        "DSGVO / GDPR Löschanfrage abgeschlossen", if (approved) GREEN else GREY,
        "Anfrage-ID" to "#$requestId",
        "Ergebnis" to if (approved) "Angenommen, die Daten wurden gelöscht/anonymisiert" else "Abgelehnt, es wurden keine Daten gelöscht",
        "Bearbeitet von" to adminId?.let(::user),
        "Hinweis" to "Der Antragsteller konnte nicht per DM informiert werden.".takeUnless { requesterInformed },
        "Zeit" to time(Instant.now())
    )

    /** Added: what happened to a punishment. */
    enum class PunishmentEvent(internal val title: String, internal val color: Color) {
        ISSUED("Strafe erteilt", ORANGE),
        FORGIVEN("Strafe zurückgenommen", GREEN),
        DELETED("Strafe gelöscht", GREY),
        EXPIRED("Strafe abgelaufen", GREY)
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
        event.title, event.color,
        "ID" to "#$punishmentId",
        "Typ" to label(action),
        "Benutzer" to user(targetUserId),
        "Ausgeführt von" to (moderatorId?.let(::user) ?: "Automatisch"),
        "Dauer" to durationMinutes?.let(::duration),
        "Kanal" to channelId?.let { "<#$it>" },
        "Grund" to reason?.let { userText(it) },
        "Zeit" to time(Instant.now())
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
        "Du hast eine Strafe erhalten", ORANGE,
        "Server" to userText(guildName),
        "Strafe" to "${label(action)} (#$punishmentId)",
        "Zeit" to time(Instant.ofEpochMilli(executedAt)),
        "Dauer" to durationMinutes?.let(::duration),
        "Endet" to expiresAt?.let { time(Instant.ofEpochMilli(it)) },
        "Grund" to userText(reason),
        // Changed: behind a link the bot does not know which punishment is meant.
        footer = when {
            appealButton == null -> null
            (appealButton as? Button)?.url != null ->
                "Wenn du die Strafe für falsch hältst, kannst du über den Link Einspruch einlegen. " +
                    "Gib dabei die Nummer #$punishmentId an."
            else -> "Wenn du die Strafe für falsch hältst, kannst du einmal Einspruch einlegen."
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
        "Einspruch gegen eine Strafe", BLUE,
        "Benutzer" to user(userId),
        "Strafe" to "${label(action)} (#$punishmentId)",
        "Erteilt" to time(Instant.ofEpochMilli(executedAt)),
        "Grund der Strafe" to reason?.let { userText(it) },
        "Einspruch" to userText(text),
        footer = "-# Zurücknehmen: `/punishment forgive` mit der Benutzer-ID $userId"
    )

    /**
     * Added: [oldText] is null if the message was not known, e.g. as it is older than the bot's
     * start. Without [newText] the bot may not read message contents, and both are left out.
     */
    fun messageEdited(
        authorId: Long, channelId: Long, link: String, oldText: String?, newText: String?
    ): MessageCreateData = message(
        "Nachricht bearbeitet", ORANGE,
        "Benutzer" to user(authorId),
        "Kanal" to "<#$channelId>",
        // Shorter, as escaping can double the length and there are two texts.
        "Vorher" to newText?.let {
            if (oldText == null) "Nicht bekannt" else userText(oldText, MAX_EDIT_LENGTH) ?: "Kein Text"
        },
        "Nachher" to newText?.let { userText(it, MAX_EDIT_LENGTH) ?: "Kein Text" },
        "Nachricht" to link,
        "Zeit" to time(Instant.now())
    )

    /** Added: [entry] is null if the message was not known, Discord only tells its id. */
    fun messageDeleted(entry: MessageCache.Entry?, channelId: Long): MessageCreateData = message(
        "Nachricht gelöscht", RED,
        "Benutzer" to (entry?.authorId?.let(::user) ?: "Nicht bekannt"),
        "Kanal" to "<#$channelId>",
        "Text" to entry?.text?.let { userText(it) },
        "Anhänge" to entry?.let { files(it.attachments) },
        "Zeit" to time(Instant.now())
    )

    /** Added: several messages deleted at once, with an excerpt of the [known] ones. */
    fun messagesDeleted(count: Int, known: List<MessageCache.Entry>, channelId: Long): MessageCreateData = message(
        "Mehrere Nachrichten gelöscht", RED,
        "Anzahl" to "$count",
        "Kanal" to "<#$channelId>",
        "Auszug" to known.take(MAX_EXCERPTS)
            .joinToString("") { entry ->
                val text = entry.text?.let { ": " + (userText(it, MAX_EXCERPT_LENGTH) ?: "Kein Text") }
                "\n<@${entry.authorId}>${text.orEmpty()}"
            }
            .ifEmpty { null },
        "Zeit" to time(Instant.now())
    )

    /** Added: a member added or removed a reaction. */
    fun reaction(added: Boolean, userId: Long, channelId: Long, link: String, emoji: String): MessageCreateData = message(
        if (added) "Reaktion hinzugefügt" else "Reaktion entfernt", if (added) GREEN else GREY,
        "Benutzer" to user(userId),
        "Kanal" to "<#$channelId>",
        "Emoji" to emoji,
        "Nachricht" to link,
        "Zeit" to time(Instant.now())
    )

    /** Added: a moderator removed all reactions of a message, or all with one [emoji]. */
    fun reactionsCleared(channelId: Long, link: String, emoji: String?): MessageCreateData = message(
        "Alle Reaktionen entfernt", GREY,
        "Kanal" to "<#$channelId>",
        "Emoji" to emoji,
        "Nachricht" to link,
        "Zeit" to time(Instant.now())
    )

    /** Added: [kind] is the changed name, e.g. "Nickname". Null means that there is none. */
    fun nameChanged(kind: String, userId: Long, old: String?, new: String?): MessageCreateData = message(
        "$kind geändert", BLUE,
        "Benutzer" to user(userId),
        "Vorher" to (old?.let { userText(it) } ?: "Keiner"),
        "Nachher" to (new?.let { userText(it) } ?: "Keiner"),
        "Zeit" to time(Instant.now())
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
        "Ausgeführt von" to (executorUserId?.let(::user) ?: "Unbekannt"),
        "Grund" to reason?.let { userText(it, MAX_REASON_LENGTH) },
        "Zeit" to time(executedAt)
    )

    private fun files(names: List<String>): String? =
        names.takeIf { it.isNotEmpty() }?.let { userText(it.joinToString(", "), MAX_REASON_LENGTH) }

    /** Added: what happened to a ticket. */
    enum class TicketEvent(internal val title: String, internal val color: Color) {
        OPENED("Ticket geöffnet", GREEN),
        CLAIMED("Ticket übernommen", BLUE),
        ASSIGNED("Ticket zugewiesen", BLUE),
        RELEASED("Ticket freigegeben", GREY),
        MEMBER_ADDED("Person zum Ticket hinzugefügt", BLUE),
        MEMBER_REMOVED("Person aus dem Ticket entfernt", GREY),
        CLOSED("Ticket geschlossen", ORANGE),
        REOPENED("Ticket wieder geöffnet", GREEN),
        // Added: the opener answered how satisfied they were.
        RATED("Ticket bewertet", BLUE)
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
        event.title, event.color,
        "Ticket" to "#$ticketId",
        "Panel" to userText(panelTitle),
        "Kanal" to channelId?.let { "<#$it>" },
        "Erstellt von" to openerId?.let(::user),
        "Ausgeführt von" to (userId?.let(::user) ?: "Automatisch"),
        "Betrifft" to targetId?.let(::user),
        "Bewertung" to stars?.let { "⭐".repeat(it) + " ($it von 5)" },
        "Grund" to reason?.let { userText(it) },
        "Zeit" to time(Instant.now()),
        footer = "-# Wieder öffnen: `/ticket reopen` mit der Nummer $ticketId".takeIf { event == TicketEvent.CLOSED }
    )

    /** Added: an admin created, changed or deleted a ticket panel. [changes] are names of settings. */
    fun ticketPanel(
        title: String,
        panelId: Long,
        panelTitle: String,
        userId: Long,
        teamRoleIds: Set<Long>,
        changes: List<String>
    ): MessageCreateData = message(
        title, BLUE,
        "Panel" to "#$panelId ${userText(panelTitle).orEmpty()}",
        "Ausgeführt von" to user(userId),
        "Geändert" to changes.joinToString(", ").ifEmpty { null },
        "Teamrollen" to roles(teamRoleIds.toList()),
        "Zeit" to time(Instant.now())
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
        "ID" to "#$id",
        "Quelle" to "$platform: ${userText(sourceName)}",
        "Kanal" to "<#$channelId>",
        "Rolle" to roleId?.let { "<@&$it>" },
        "Ausgeführt von" to user(userId),
        "Zeit" to time(Instant.now())
    )

    /** Added: [channelId] is null if feedback of this category is not possible any more. */
    fun feedbackChannel(category: String, channelId: Long?, roleId: Long?, userId: Long): MessageCreateData = message(
        if (channelId == null) "Feedback-Kanal entfernt" else "Feedback-Kanal festgelegt", BLUE,
        "Kategorie" to category,
        "Kanal" to channelId?.let { "<#$it>" },
        "Teamrolle" to roleId?.let { "<@&$it>" },
        "Ausgeführt von" to user(userId),
        "Zeit" to time(Instant.now())
    )

    /** Added: without the text, which can be erased in the feedback channel but not here. */
    fun feedbackCreated(id: Long, category: String, userId: Long, link: String): MessageCreateData = message(
        "Neues Feedback", GREEN,
        "ID" to "#$id",
        "Kategorie" to category,
        "Benutzer" to user(userId),
        "Nachricht" to link,
        "Zeit" to time(Instant.now())
    )

    /** Added: the team decided about feedback. */
    fun feedbackStatus(id: Long, status: String, comment: String?, userId: Long, link: String?): MessageCreateData = message(
        "Feedback-Status geändert", BLUE,
        "ID" to "#$id",
        "Status" to status,
        "Antwort" to comment?.let { userText(it) },
        "Ausgeführt von" to user(userId),
        "Nachricht" to link,
        "Zeit" to time(Instant.now())
    )

    /** Added: a channel was archived or restored, or the category changed. [fields] are already escaped. */
    fun archive(title: String, userId: Long, vararg fields: Pair<String, String?>): MessageCreateData = message(
        title, BLUE, *fields,
        "Ausgeführt von" to user(userId),
        "Zeit" to time(Instant.now())
    )

    /** Added: the word filter was changed. [fields] are already escaped. */
    fun wordFilter(title: String, userId: Long, vararg fields: Pair<String, String?>): MessageCreateData = message(
        title, BLUE, *fields,
        "Ausgeführt von" to user(userId),
        "Zeit" to time(Instant.now())
    )

    /** Added: features were turned on or off with /features. */
    fun features(enabled: List<String>, disabled: List<String>, userId: Long): MessageCreateData = message(
        "Features geändert", BLUE,
        "Eingeschaltet" to enabled.joinToString(", ").ifEmpty { null },
        "Ausgeschaltet" to disabled.joinToString(", ").ifEmpty { null },
        "Ausgeführt von" to user(userId),
        "Zeit" to time(Instant.now())
    )

    /** [count] messages were not posted because too many arrived at once. */
    fun dropped(count: Int): MessageCreateData = message(
        "Log-Meldungen ausgelassen", GREY,
        "Anzahl" to "$count",
        "Hinweis" to "Es kamen zu viele Meldungen auf einmal. Moderationsaktionen stehen vollständig in der Datenbank."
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
            text("### $title")
            separator()
            text(fields.filter { it.second != null }.joinToString("\n") { (name, value) -> "**$name:** $value" })
            if (footer != null) {
                separator()
                text(footer)
            }
            if (buttons.isNotEmpty()) actionRow(buttons)
        }
    }

    // The id is added because the mention is unreadable once the user left the server.
    // Changed: users whose data was erased cannot be mentioned.
    private fun user(id: Long) = if (id == DeletedUser.ID) DeletedUser.NAME else "<@$id> (`$id`)"

    private fun time(time: TemporalAccessor) = TimeFormat.DATE_TIME_SHORT.format(time)

    private fun roles(ids: List<Long>): String? {
        if (ids.isEmpty()) return null
        val shown = ids.take(MAX_ROLES).joinToString(", ") { "<@&$it>" }
        val hidden = ids.size - MAX_ROLES
        return if (hidden > 0) "$shown und $hidden weitere" else shown
    }

    internal fun duration(minutes: Long): String {
        val parts = listOf(minutes / 1440 to "Tg.", minutes / 60 % 24 to "Std.", minutes % 60 to "Min.")
        return parts.filter { it.first > 0 }.joinToString(" ") { "${it.first} ${it.second}" }.ifEmpty { "0 Min." }
    }

    /** Text written by users: on one line, shortened, and without effect as markdown or mention. */
    internal fun userText(text: String, maxLength: Int = MAX_VALUE_LENGTH): String? {
        val line = text.replace(Regex("\\s+"), " ").trim()
        val short = if (line.length > maxLength) line.take(maxLength - 1) + "…" else line
        return short.replace(Regex("[\\\\*_~`|<\\[\\]]")) { "\\" + it.value }.ifEmpty { null }
    }

    private fun label(action: ModerationAction): String = when (action) {
        ModerationAction.BAN -> "Ban"
        ModerationAction.UNBAN -> "Entbannung"
        ModerationAction.TIMEOUT -> "Timeout"
        ModerationAction.KICK -> "Kick"
        ModerationAction.ROLE_ADD -> "Rolle vergeben"
        ModerationAction.ROLE_REMOVE -> "Rolle entfernt"
        ModerationAction.HONEYPOT_ROLE -> "Catch-Zone-Rolle vergeben"
        ModerationAction.SPY_ROLE -> "Spy-Rolle vergeben"
        ModerationAction.UNDERCOVER_ROLE -> "Undercover-Rolle vergeben"
        ModerationAction.LOG_ONLY -> "Nur protokolliert"
        // Added: /punishment.
        ModerationAction.WARN -> "Verwarnung"
        ModerationAction.MUTE -> "Mute"
        ModerationAction.TEMPBAN -> "Tempban"
        // Added: removed by hand.
        ModerationAction.TIMEOUT_REMOVE -> "Timeout aufgehoben"
        // Added: SOFTBAN.
        ModerationAction.SOFTBAN -> "Softban (gebannt und sofort entbannt)"
    }
}
