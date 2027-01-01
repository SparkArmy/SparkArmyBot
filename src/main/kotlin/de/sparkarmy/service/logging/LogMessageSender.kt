package de.sparkarmy.service.logging

import de.sparkarmy.coroutines.newCoroutineScope
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Webhook
import net.dv8tion.jda.api.entities.channel.attribute.IWebhookContainer
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private val logger = KotlinLogging.logger {}

/**
 * The only way to write into log channels.
 * Changed: also posts the notifications about videos and streams, see [Appearance].
 *
 * Posts through a webhook owned by the bot, which is looked up or created on first use and then
 * kept in memory; its token is a secret and therefore not stored in the database. If no webhook
 * can be used, the bot posts the same message itself. Never pings anyone, except for
 * [Appearance.pingRoleId].
 */
@BService
class LogMessageSender {

    /** A posted [message] and the [channel] it was posted to. */
    class Sent(val channel: GuildMessageChannel, val message: Message)

    /** Added: [username] is shown instead of the name of the webhook, [pingRoleId] is the only role pinged. */
    class Appearance(val username: String, val pingRoleId: Long?)

    private class Job(val channels: List<GuildMessageChannel>, val message: MessageCreateData)

    /** Messages waiting for one channel, sent one after another by a single worker. */
    private class Queue {
        val jobs = Channel<Job>(Channel.UNLIMITED)
        val pending = AtomicInteger()
        val dropped = AtomicInteger()
    }

    private val scope = newCoroutineScope<LogMessageSender>()

    // All maps are keyed by channel id and therefore bounded by the number of log channels.
    private val queues = ConcurrentHashMap<Long, Queue>()
    private val webhooks = ConcurrentHashMap<Long, Webhook>()
    private val webhookMutexes = ConcurrentHashMap<Long, Mutex>()

    /** Channels whose webhook could not be created (e.g. limit reached), with the time to retry. */
    private val webhookRetryAt = ConcurrentHashMap<Long, Long>()

    /** Channels already reported for the missing permission, so a raid does not flood the console. */
    private val permissionWarned = ConcurrentHashMap.newKeySet<Long>()

    /**
     * Sends [message] in the background to the first of [channels] which accepts it.
     *
     * Returns at once, so logging cannot hold up moderation actions or run into the listener
     * timeout. At most [MAX_PENDING] messages wait per channel; further ones are dropped, and
     * their number is posted once the queue is empty.
     */
    fun enqueue(channels: List<GuildMessageChannel>, message: MessageCreateData) {
        val first = channels.firstOrNull() ?: return
        val queue = queues.computeIfAbsent(first.idLong) { startQueue() }

        if (queue.pending.incrementAndGet() > MAX_PENDING) {
            queue.pending.decrementAndGet()
            queue.dropped.incrementAndGet()
            return
        }
        queue.jobs.trySend(Job(channels, message))
    }

    private fun startQueue(): Queue {
        val queue = Queue()
        scope.launch {
            for (job in queue.jobs) {
                try {
                    send(job.channels, job.message)
                    // Reported only after the rush, otherwise every second message would be a notice.
                    if (queue.pending.get() == 1) {
                        val dropped = queue.dropped.getAndSet(0)
                        if (dropped > 0) {
                            logger.warn { "Dropped $dropped log messages for channel ${job.channels.first().idLong}" }
                            send(job.channels, LogMessages.of(job.channels.first().guild.idLong).dropped(dropped))
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // The worker must survive, it is never restarted.
                    logger.error(e) { "Failed to process a log message" }
                } finally {
                    queue.pending.decrementAndGet()
                }
            }
        }
        return queue
    }

    /**
     * Sends [message] to the first of [channels] which accepts it and returns where it was
     * posted, or null if none did. Failures are logged, not thrown.
     */
    suspend fun send(
        channels: List<GuildMessageChannel>,
        message: MessageCreateData,
        // Added: only for messages which are no log messages.
        appearance: Appearance? = null
    ): Sent? {
        for (channel in channels) {
            try {
                // Changed: the message is returned as well, its id is needed to edit it later.
                val sent = sendByWebhook(channel, message, appearance) ?: run {
                    val action = channel.sendMessage(message).setAllowedMentions(emptyList<Message.MentionType>())
                    appearance?.pingRoleId?.let { action.mentionRoles(it) }
                    action.await()
                }
                return Sent(channel, sent)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to post a log message to channel ${channel.idLong}: $e" }
            }
        }
        logger.warn { "Log message could not be delivered to any of the channels ${channels.map { it.idLong }}" }
        return null
    }

    /**
     * Added: replaces the content of a message posted by [send]. Returns false if that failed, e.g.
     * because the message or the webhook it was posted with has been deleted.
     */
    suspend fun edit(channel: GuildMessageChannel, messageId: Long, message: MessageCreateData): Boolean {
        val data = MessageEditData.fromCreateData(message)
        try {
            val webhook = webhookContainer(channel)?.let { webhookOf(it) }
            if (webhook != null) {
                val action = webhook.editMessageById(messageId, data)
                    .setAllowedMentions(emptyList<Message.MentionType>())
                if (channel is ThreadChannel) action.setThreadId(channel.idLong)
                action.await()
                return true
            }
        } catch (e: ErrorResponseException) {
            // The bot may have posted the message itself, so it gets a try as well.
            logger.debug { "Webhook could not edit message $messageId in channel ${channel.idLong}: $e" }
        }
        return try {
            channel.editMessageById(messageId, data).setAllowedMentions(emptyList<Message.MentionType>()).await()
            true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to edit log message $messageId in channel ${channel.idLong}: $e" }
            false
        }
    }

    /** Returns null if the message was not sent and the bot has to send it itself. */
    private suspend fun sendByWebhook(
        channel: GuildMessageChannel, message: MessageCreateData, appearance: Appearance?
    ): Message? {
        val container = webhookContainer(channel) ?: return null

        // A webhook deleted in Discord is only noticed when sending, so replace it once.
        repeat(2) {
            val webhook = webhookOf(container) ?: return null
            try {
                val action = webhook.sendMessage(message)
                    .setAllowedMentions(emptyList<Message.MentionType>())
                    // Set per message, so a new avatar of the bot is picked up.
                    .setAvatarUrl(container.jda.selfUser.effectiveAvatarUrl)
                if (appearance != null) {
                    action.setUsername(appearance.username)
                    appearance.pingRoleId?.let { action.mentionRoles(it) }
                }
                // The webhook belongs to the parent channel, the thread is only its target.
                if (channel is ThreadChannel) action.setThreadId(channel.idLong)
                return action.await()
            } catch (e: ErrorResponseException) {
                if (e.errorResponse != ErrorResponse.UNKNOWN_WEBHOOK &&
                    e.errorResponse != ErrorResponse.INVALID_WEBHOOK_TOKEN
                ) {
                    logger.warn { "Webhook of channel ${container.idLong} failed, the bot posts itself: $e" }
                    return null
                }
                // Only this instance, another coroutine may have replaced it already.
                webhooks.remove(container.idLong, webhook)
            }
        }
        return null
    }

    /** The bot's own webhook of [container], or null if there is none and none can be created. */
    private suspend fun webhookOf(container: IWebhookContainer): Webhook? {
        val id = container.idLong
        webhooks[id]?.let { return it }

        if (!mayManageWebhooks(container)) {
            if (permissionWarned.add(id)) {
                logger.warn { "Missing MANAGE_WEBHOOKS in channel $id of guild ${container.guild.idLong}, the bot posts log messages itself" }
            }
            return null
        }
        permissionWarned.remove(id)

        // One coroutine at a time, otherwise a raid would create several webhooks.
        return webhookMutexes.computeIfAbsent(id) { Mutex() }.withLock {
            webhooks[id]?.let { return@withLock it }
            if ((webhookRetryAt[id] ?: 0L) > System.currentTimeMillis()) return@withLock null

            try {
                val selfId = container.jda.selfUser.idLong
                val webhook = container.retrieveWebhooks().await()
                    // The token is missing on webhooks the bot cannot post with.
                    .firstOrNull { it.token != null && it.ownerAsUser?.idLong == selfId }
                    ?: container.createWebhook(WEBHOOK_NAME).await()
                webhookRetryAt.remove(id)
                webhooks[id] = webhook
                webhook
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                webhookRetryAt[id] = System.currentTimeMillis() + RETRY_DELAY.toMillis()
                logger.warn { "No webhook available in channel $id of guild ${container.guild.idLong}, the bot posts log messages itself: $e" }
                null
            }
        }
    }

    companion object {
        internal const val WEBHOOK_NAME = "Spark Army Logs"
        internal const val MAX_PENDING = 100
        private val RETRY_DELAY = Duration.ofMinutes(10)

        /** Threads have no webhooks of their own, their parent channel's are used. */
        private fun webhookContainer(channel: GuildMessageChannel): IWebhookContainer? =
            (if (channel is ThreadChannel) channel.parentChannel else channel) as? IWebhookContainer

        private fun mayManageWebhooks(container: IWebhookContainer): Boolean =
            container.guild.selfMember.hasPermission(container, Permission.MANAGE_WEBHOOKS)

        /** Whether log messages in [channel] can be posted through a webhook. */
        fun canUseWebhook(channel: GuildMessageChannel): Boolean =
            webhookContainer(channel)?.let { mayManageWebhooks(it) } == true
    }
}
