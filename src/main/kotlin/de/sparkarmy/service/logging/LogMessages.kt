package de.sparkarmy.service.logging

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

    /** A member wrote into a catch zone. */
    fun catchZoneHit(
        userId: Long,
        channelId: Long,
        action: ModerationAction,
        roleId: Long?,
        durationMinutes: Long?,
        reason: String?
    ): MessageCreateData = message(
        "Catch-Zone ausgelöst", RED,
        "Benutzer" to user(userId),
        "Kanal" to "<#$channelId>",
        "Aktion" to label(action),
        "Rolle" to roleId?.let { "<@&$it>" },
        "Dauer" to durationMinutes?.let(::duration),
        "Grund" to reason?.let(::userText),
        "Zeit" to time(Instant.now())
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
        "Grund" to reason?.let(::userText),
        "Zeit" to time(executedAt)
    )

    /**
     * A user asked for the deletion of their data. Changed: both decisions finish the request.
     * Changed: decided with [buttons], the commands are only mentioned as an alternative.
     */
    fun gdprRequest(
        userId: Long,
        requestId: Long,
        requestedAt: Instant,
        buttons: List<ActionRowChildComponent> = emptyList()
    ): MessageCreateData = message(
        "Neue DSGVO / GDPR Löschanfrage", BLUE,
        "Benutzer" to user(userId),
        "Anfrage-ID" to "#$requestId",
        "Zeit" to time(requestedAt),
        footer = "Annehmen löscht die Daten endgültig.\n" +
            "-# Alternativ: `/gdpr approve $requestId` oder `/gdpr reject $requestId`",
        buttons = buttons
    )

    /** Added: replaces [gdprRequest] once the request is closed. */
    fun gdprRequestClosed(
        userId: Long,
        requestId: Long,
        requestedAt: Instant,
        approved: Boolean
    ): MessageCreateData = message(
        "DSGVO / GDPR Löschanfrage", if (approved) GREEN else GREY,
        "Benutzer" to user(userId),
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
        "Grund" to reason?.let(::userText),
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
        "Grund der Strafe" to reason?.let(::userText),
        "Einspruch" to userText(text),
        footer = "-# Zurücknehmen: `/punishment forgive` mit der Benutzer-ID $userId"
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
    private fun user(id: Long) = "<@$id> (`$id`)"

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
    internal fun userText(text: String): String? {
        val line = text.replace(Regex("\\s+"), " ").trim()
        val short = if (line.length > MAX_VALUE_LENGTH) line.take(MAX_VALUE_LENGTH - 1) + "…" else line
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
    }
}
