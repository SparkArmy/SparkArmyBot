package de.sparkarmy.service.notification

import de.sparkarmy.model.notification.NotificationPlatform
import de.sparkarmy.service.language.Texts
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

/** Added: messages about videos and streams, in the language of the server. */
object NotificationMessages {

    private val YOUTUBE_RED = Color(0xFF, 0x00, 0x33)
    private val TWITCH_PURPLE = Color(0x91, 0x46, 0xFF)
    private val GREY = Color(0x95, 0xA5, 0xA6)
    private const val MAX_TITLE_LENGTH = 200

    fun published(notification: Notification, content: Content, texts: Texts): MessageCreateData {
        val live = notification.platform == NotificationPlatform.TWITCH
        val default = texts[if (live) "notification.live" else "notification.video"]
        // The own text comes from an admin and keeps its formatting, inserted values do not.
        val text = fill(notification.text ?: default, notification.sourceName, content, texts)
        val ping = notification.roleId?.let { "<@&$it> " }.orEmpty()
        val details = listOfNotNull(
            content.game?.ifBlank { null }?.let { "**${texts["field.category"]}:** ${LogMessages.userText(it, 100)}" },
            if (live) "**${texts["notification.started"]}:** ${TimeFormat.RELATIVE.format(content.publishedAt)}" else null
        )
        return MessageCreate(useComponentsV2 = true) {
            text(ping + text)
            container {
                accentColor = if (live) TWITCH_PURPLE else YOUTUBE_RED
                text((listOf("### ${title(content.title, texts)}") + details).joinToString("\n"))
                components += MediaGallery.of(MediaGalleryItem.fromUrl(content.imageUrl))
                actionRow(Button.link(content.url, texts[if (live) "button.to_stream" else "button.to_video"]))
            }
        }
    }

    /** Replaces [published] once the stream is over. [duration] is null if the bot missed the end. */
    fun streamEnded(name: String, title: String, url: String, duration: Duration?, texts: Texts): MessageCreateData =
        MessageCreate(useComponentsV2 = true) {
            container {
                accentColor = GREY
                text("### ${title(title, texts)}")
                text(
                    texts["notification.ended", "name" to LogMessages.userText(name, 100)] +
                        duration?.let { "\n**${texts["field.duration"]}:** ${LogMessages(texts).duration(it.toMinutes())}" }.orEmpty()
                )
                actionRow(Button.link(url, texts["button.to_channel"]))
            }
        }

    // In one pass, so a title containing a placeholder is not replaced again.
    private fun fill(text: String, name: String, content: Content, texts: Texts) = PLACEHOLDER.replace(text) {
        when (it.groupValues[1]) {
            "name" -> LogMessages.userText(name, 100).orEmpty()
            "title" -> title(content.title, texts)
            else -> content.url
        }
    }

    private fun title(title: String, texts: Texts) = LogMessages.userText(title, MAX_TITLE_LENGTH) ?: texts["notification.untitled"]

    private val PLACEHOLDER = Regex("\\{(name|title|link)}")
}
