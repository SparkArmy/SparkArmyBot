package de.sparkarmy.service.notification

import de.sparkarmy.model.notification.NotificationPlatform
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.notification.NotificationService.Notification
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.mediagallery.MediaGallery
import net.dv8tion.jda.api.components.mediagallery.MediaGalleryItem
import net.dv8tion.jda.api.utils.TimeFormat
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import java.awt.Color
import java.time.Duration
import java.time.Instant

/** Added: a new video or a running stream. */
data class Content(
    val id: String,
    val title: String,
    val url: String,
    val imageUrl: String,
    /** When the video was published or the stream started. */
    val publishedAt: Instant,
    /** Twitch only. */
    val game: String? = null
)

/** Added: messages about videos and streams, German like the other public texts of the bot. */
object NotificationMessages {

    private val YOUTUBE_RED = Color(0xFF, 0x00, 0x33)
    private val TWITCH_PURPLE = Color(0x91, 0x46, 0xFF)
    private val GREY = Color(0x95, 0xA5, 0xA6)
    private const val MAX_TITLE_LENGTH = 200

    fun published(notification: Notification, content: Content): MessageCreateData {
        val live = notification.platform == NotificationPlatform.TWITCH
        val default = if (live) "**{name}** ist jetzt live!" else "**{name}** hat ein neues Video veröffentlicht!"
        // The own text comes from an admin and keeps its formatting, inserted values do not.
        val text = fill(notification.text ?: default, notification.sourceName, content)
        val ping = notification.roleId?.let { "<@&$it> " }.orEmpty()
        val details = listOfNotNull(
            content.game?.ifBlank { null }?.let { "**Kategorie:** ${LogMessages.userText(it, 100)}" },
            if (live) "**Gestartet:** ${TimeFormat.RELATIVE.format(content.publishedAt)}" else null
        )
        return MessageCreate(useComponentsV2 = true) {
            text(ping + text)
            container {
                accentColor = if (live) TWITCH_PURPLE else YOUTUBE_RED
                text((listOf("### ${title(content.title)}") + details).joinToString("\n"))
                components += MediaGallery.of(MediaGalleryItem.fromUrl(content.imageUrl))
                actionRow(Button.link(content.url, if (live) "Zum Stream" else "Zum Video"))
            }
        }
    }

    /** Replaces [published] once the stream is over. [duration] is null if the bot missed the end. */
    fun streamEnded(name: String, title: String, url: String, duration: Duration?): MessageCreateData =
        MessageCreate(useComponentsV2 = true) {
            container {
                accentColor = GREY
                text("### ${title(title)}")
                text(
                    "**${LogMessages.userText(name, 100)}** war live, der Stream ist beendet." +
                        duration?.let { "\n**Dauer:** ${LogMessages.duration(it.toMinutes())}" }.orEmpty()
                )
                actionRow(Button.link(url, "Zum Kanal"))
            }
        }

    // In one pass, so a title containing a placeholder is not replaced again.
    private fun fill(text: String, name: String, content: Content) = PLACEHOLDER.replace(text) {
        when (it.groupValues[1]) {
            "name" -> LogMessages.userText(name, 100).orEmpty()
            "title" -> title(content.title)
            else -> content.url
        }
    }

    private fun title(title: String) = LogMessages.userText(title, MAX_TITLE_LENGTH) ?: "Ohne Titel"

    private val PLACEHOLDER = Regex("\\{(name|title|link)}")
}
