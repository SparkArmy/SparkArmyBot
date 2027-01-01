package de.sparkarmy.service.notification

import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.notification.NotificationService.Notification
import de.sparkarmy.service.notification.NotificationService.OpenPost
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import java.time.Duration

private val logger = KotlinLogging.logger {}

/** Added: posts videos and streams through webhooks, each of them only once. */
@BService
class NotificationPublisher(
    private val service: NotificationService,
    private val sender: LogMessageSender
) {

    /** Returns false if it was posted before or could not be posted. */
    suspend fun publish(guild: Guild, notification: Notification, content: Content): Boolean {
        val channel = guild.getChannelById(GuildMessageChannel::class.java, notification.channelId)
        if (channel == null) {
            logger.debug { "Channel of notification ${notification.id} does not exist (any more)" }
            return false
        }
        val postId = service.claim(notification, content) ?: return false
        val sent = sender.send(
            listOf(channel),
            NotificationMessages.published(notification, content, Texts.of(notification.guildId)),
            LogMessageSender.Appearance(notification.platform.displayName, notification.roleId)
        )
        if (sent == null) {
            service.release(postId)
            return false
        }
        service.setMessage(postId, sent.message.idLong)
        return true
    }

    /** Changes the message of a stream which is over. */
    suspend fun streamEnded(guild: Guild, post: OpenPost, duration: Duration?) {
        // Marked first: if the message is gone, trying again would not help.
        service.markEnded(post.id)
        val channel = guild.getChannelById(GuildMessageChannel::class.java, post.channelId) ?: return
        val message = NotificationMessages.streamEnded(
            post.notification.sourceName, post.title, post.url, duration, Texts.of(post.notification.guildId)
        )
        sender.edit(channel, post.messageId ?: return, message)
    }
}
