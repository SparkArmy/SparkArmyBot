package de.sparkarmy.service.notification

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import de.sparkarmy.config.Config
import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.virtualExecutor
import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.YouTubeSubscriptionEntity
import de.sparkarmy.database.table.YouTubeSubscriptions
import de.sparkarmy.model.notification.NotificationPlatform
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.dv8tion.jda.api.entities.Guild
import org.jetbrains.exposed.v1.core.eq
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Added: new YouTube videos by PubSubHubbub. The bot subscribes to a channel at Google's hub, which
 * then calls the bot's HTTP server for every new or changed video.
 *
 * Does nothing without the block `youtube` in config.json.
 */
@BService
class YouTubeHub(
    config: Config,
    private val dbContext: DBContext,
    private val service: NotificationService,
    private val publisher: NotificationPublisher
) {

    private class Subscription(val channelId: String, val secret: String)

    private val settings = config.youtube
    val isConfigured: Boolean get() = settings != null

    private val scope = newCoroutineScope<YouTubeHub>()
    private val client by lazy {
        HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build()
    }
    // One at a time: the job and /notification create could subscribe to the same channel.
    private val subscribeMutex = Mutex()

    /**
     * Starts the HTTP server and returns the port, or null if it is not configured or failed.
     * The bot itself keeps working in that case.
     */
    fun start(findGuild: (Long) -> Guild?): Int? {
        val settings = settings ?: return null
        return try {
            val server = HttpServer.create(InetSocketAddress(settings.bindAddress, settings.port), 0)
            server.executor = virtualExecutor
            // All paths, as the reverse proxy may or may not remove its own prefix.
            server.createContext("/") { exchange -> handle(exchange, findGuild) }
            server.start()
            logger.info { "Waiting for YouTube notifications on ${server.address}" }
            server.address.port
        } catch (e: Exception) {
            logger.error(e) { "Failed to start the server for YouTube notifications on port ${settings.port}" }
            null
        }
    }

    private fun handle(exchange: HttpExchange, findGuild: (Long) -> Guild?) = exchange.use {
        try {
            val query = parseQuery(exchange.requestURI.rawQuery)
            // Unknown tokens are either old subscriptions or somebody guessing.
            val subscription = query["token"]?.let { token -> runBlocking { findByToken(token) } }
            when {
                subscription == null -> exchange.answer(404)
                exchange.requestMethod == "GET" -> confirm(exchange, query, subscription)
                exchange.requestMethod == "POST" -> receive(exchange, subscription, findGuild)
                else -> exchange.answer(405)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to answer a request of the YouTube hub: $e" }
            // The hub tries again later.
            runCatching { exchange.answer(500) }
        }
    }

    /** The hub asks if a subscription was really wanted. */
    private fun confirm(exchange: HttpExchange, query: Map<String, String>, subscription: Subscription) {
        val challenge = query["hub.challenge"]
        if (query["hub.mode"] == "denied") {
            logger.warn { "The YouTube hub refused the subscription to ${subscription.channelId}" }
            return exchange.answer(200)
        }
        if (query["hub.mode"] != "subscribe" || query["hub.topic"] != topic(subscription.channelId) || challenge == null) {
            return exchange.answer(404)
        }
        val lease = (query["hub.lease_seconds"]?.toLongOrNull() ?: LEASE.toSeconds()).coerceIn(0, LEASE.toSeconds())
        runBlocking { setExpiry(subscription.channelId, Instant.now().plusSeconds(lease)) }
        exchange.answer(200, challenge)
    }

    private fun receive(exchange: HttpExchange, subscription: Subscription, findGuild: (Long) -> Guild?) {
        val body = exchange.requestBody.readNBytes(MAX_BODY + 1)
        if (body.size > MAX_BODY) return exchange.answer(413)
        val signed = YouTubeFeed.isSigned(body, exchange.requestHeaders.getFirst("X-Hub-Signature"), subscription.secret)
        // A wrong signature is accepted but ignored, as the specification demands.
        exchange.answer(204)
        if (!signed) {
            logger.warn { "Ignored a YouTube notification with a wrong signature for ${subscription.channelId}" }
            return
        }
        // Posting may take longer than the hub waits.
        scope.launch {
            try {
                YouTubeFeed.parse(body).filter { it.channelId == subscription.channelId }.forEach { publish(it, findGuild) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to process a YouTube notification for ${subscription.channelId}: $e" }
            }
        }
    }

    internal suspend fun publish(video: YouTubeFeed.Video, findGuild: (Long) -> Guild?) {
        if (video.channelName.isNotEmpty()) {
            service.rename(NotificationPlatform.YOUTUBE, video.channelId, video.channelName)
        }
        // Changes of old videos are reported as well.
        if (video.published.isBefore(Instant.now().minus(MAX_AGE))) return
        val content = Content(
            id = video.id,
            title = video.title,
            url = "https://www.youtube.com/watch?v=${video.id}",
            imageUrl = "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg",
            publishedAt = video.published
        )
        for (notification in service.findActive(NotificationPlatform.YOUTUBE, video.channelId)) {
            if (video.published.isBefore(notification.createdAt)) continue
            val guild = findGuild(notification.guildId) ?: continue
            publisher.publish(guild, notification, content)
        }
    }

    /** Subscribes to all channels which need it, renews what expires soon and forgets the others. */
    suspend fun updateSubscriptions() {
        val settings = settings ?: return
        subscribeMutex.withLock {
            val wanted = service.findActive(NotificationPlatform.YOUTUBE).mapTo(linkedSetOf()) { it.sourceId }
            val due = dbContext.doTransaction {
                val now = Instant.now()
                val rows = YouTubeSubscriptionEntity.all().toList()
                // Without its token, further calls of the hub are refused until the subscription expires.
                rows.filter { it.channelId !in wanted }.forEach { it.delete() }
                val known = rows.associateBy { it.channelId }
                wanted.mapNotNull { channelId ->
                    val row = known[channelId] ?: YouTubeSubscriptionEntity.new {
                        this.channelId = channelId
                        token = randomHex()
                        secret = randomHex()
                        requestedAt = 0
                    }
                    val expires = row.expiresAt?.let(Instant::ofEpochMilli)
                    val fresh = expires != null && expires.isAfter(now.plus(RENEW_BEFORE))
                    val waiting = Instant.ofEpochMilli(row.requestedAt).isAfter(now.minus(RETRY_AFTER))
                    if (fresh || waiting) return@mapNotNull null
                    row.requestedAt = now.toEpochMilli()
                    Triple(channelId, row.token, row.secret)
                }
            }
            for ((channelId, token, secret) in due) subscribe(settings.publicUrl, channelId, token, secret)
        }
    }

    private suspend fun subscribe(publicUrl: String, channelId: String, token: String, secret: String) {
        val form = mapOf(
            "hub.callback" to publicUrl.trimEnd('/') + "?token=$token",
            "hub.mode" to "subscribe",
            "hub.topic" to topic(channelId),
            "hub.verify" to "async",
            "hub.secret" to secret,
            "hub.lease_seconds" to LEASE.toSeconds().toString()
        ).map { (key, value) -> "$key=${URLEncoder.encode(value, Charsets.UTF_8)}" }.joinToString("&")
        try {
            val request = HttpRequest.newBuilder(URI(hubUrl)).timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build()
            val response = withContext(Dispatchers.IO) { client.send(request, HttpResponse.BodyHandlers.ofString()) }
            if (response.statusCode() !in 200..299) {
                logger.warn { "The YouTube hub answered ${response.statusCode()} for $channelId: ${response.body().take(200)}" }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to subscribe to YouTube channel $channelId, trying again in ${RETRY_AFTER.toMinutes()} minutes: $e" }
        }
    }

    /** Only changed by tests. */
    internal var hubUrl = "https://pubsubhubbub.appspot.com/subscribe"

    private suspend fun findByToken(token: String): Subscription? = dbContext.doTransaction {
        YouTubeSubscriptionEntity.find { YouTubeSubscriptions.token eq token }.firstOrNull()
            ?.let { Subscription(it.channelId, it.secret) }
    }

    private suspend fun setExpiry(channelId: String, expiresAt: Instant) = dbContext.doTransaction {
        YouTubeSubscriptionEntity.find { YouTubeSubscriptions.channelId eq channelId }.firstOrNull()
            ?.expiresAt = expiresAt.toEpochMilli()
    }

    companion object {
        private val TIMEOUT = Duration.ofSeconds(10)
        /** The longest the hub allows. */
        private val LEASE = Duration.ofDays(10)
        private val RENEW_BEFORE = Duration.ofDays(2)
        private val RETRY_AFTER = Duration.ofHours(1)
        /** Longer than the bot is usually offline; the hub delivers missed videos later. */
        private val MAX_AGE = Duration.ofHours(48)
        private const val MAX_BODY = 256 * 1024
        private val random = SecureRandom()

        internal fun topic(channelId: String) = "https://www.youtube.com/xml/feeds/videos.xml?channel_id=$channelId"

        private fun randomHex() = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        private fun parseQuery(query: String?): Map<String, String> = query.orEmpty().split('&')
            .filter { '=' in it }
            .associate {
                val (key, value) = it.split('=', limit = 2)
                URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
            }

        private fun HttpExchange.answer(status: Int, text: String = "") {
            val bytes = text.toByteArray()
            responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
            responseHeaders.set("X-Content-Type-Options", "nosniff")
            sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) responseBody.write(bytes)
        }
    }
}
