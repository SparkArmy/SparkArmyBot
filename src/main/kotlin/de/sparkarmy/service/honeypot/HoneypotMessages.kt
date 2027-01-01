package de.sparkarmy.service.honeypot

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.service.language.Texts
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.messages.MessageEditData
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

private val logger = KotlinLogging.logger {}

/** Added: the message of the bot in a honeypot channel, with the text, the image and the counter. */
@BService
class HoneypotMessages(private val service: HoneypotService) {

    private val scope = newCoroutineScope<HoneypotMessages>()

    /** Channels whose message is going to be changed soon. */
    private val scheduled = ConcurrentHashMap.newKeySet<Long>()

    internal var refreshDelay = 5.seconds

    /** Posts the message for the stored configuration and removes the former one. Discord errors are thrown. */
    suspend fun post(channel: GuildMessageChannel) {
        val guildId = channel.guild.idLong
        val config = service.getConfig(guildId, channel.idLong) ?: return
        val message = channel.sendMessage(HoneypotService.message(config.content, config.imageUrl, config.hits, Texts.of(guildId)))
            // Mentions in the text do not ping.
            .setAllowedMentions(emptyList<Message.MentionType>())
            .await()
        service.setMessageId(guildId, channel.idLong, message.idLong)

        val former = config.messageId ?: return
        try {
            channel.deleteMessageById(former).await()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.debug { "The former message of honeypot ${channel.idLong} could not be deleted: $e" }
        }
    }

    /** Shows the stored configuration and counter in the posted message. Returns false if there is none. */
    suspend fun refresh(guild: Guild, channelId: Long): Boolean {
        val config = service.getConfig(guild.idLong, channelId) ?: return false
        val messageId = config.messageId ?: return false
        val channel = guild.getChannelById(GuildMessageChannel::class.java, channelId) ?: return false
        val message = HoneypotService.message(config.content, config.imageUrl, config.hits, Texts.of(guild.idLong))
        return try {
            channel.editMessageById(messageId, MessageEditData.fromCreateData(message))
                .setAllowedMentions(emptyList<Message.MentionType>())
                .await()
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Deleted by hand, no need to try again with every hit.
            if (e is ErrorResponseException && e.errorResponse == ErrorResponse.UNKNOWN_MESSAGE) {
                service.setMessageId(guild.idLong, channelId, null)
            } else {
                logger.warn { "Failed to change the message of honeypot $channelId in guild ${guild.idLong}: $e" }
            }
            false
        }
    }

    /** Updates the counter in the background. Hits shortly after one another lead to a single change. */
    fun scheduleRefresh(guild: Guild, channelId: Long) {
        if (!scheduled.add(channelId)) return
        scope.launch {
            try {
                delay(refreshDelay)
            } finally {
                // Before reading the counter, so a hit from now on leads to another change.
                scheduled.remove(channelId)
            }
            refresh(guild, channelId)
        }
    }
}
