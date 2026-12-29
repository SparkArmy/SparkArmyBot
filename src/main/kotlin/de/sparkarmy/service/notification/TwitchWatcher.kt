package de.sparkarmy.service.notification

import de.sparkarmy.model.notification.NotificationPlatform
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import net.dv8tion.jda.api.entities.Guild
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/** Added: compares who is live with what was posted. [check] must not run twice at once. */
@BService
class TwitchWatcher(
    private val service: NotificationService,
    private val publisher: NotificationPublisher,
    private val twitch: TwitchApi
) {

    private class Seen(var at: Instant, var misses: Int)

    // Posts which were live since the start of the bot. Bounded by the number of open posts.
    private val seen = HashMap<Long, Seen>()

    suspend fun check(findGuild: (Long) -> Guild?) {
        if (!twitch.isConfigured) return
        val notifications = service.findActive(NotificationPlatform.TWITCH)
        val open = service.findOpenStreams()
        val userIds = (notifications + open.map { it.notification }).mapTo(linkedSetOf()) { it.sourceId }
        if (userIds.isEmpty()) return
        // Throws if Twitch cannot be reached, otherwise every stream would look like it ended.
        val live = twitch.findLive(userIds)

        endStreams(open, live, findGuild)
        for (notification in notifications) {
            val stream = live[notification.sourceId] ?: continue
            val guild = findGuild(notification.guildId) ?: continue
            if (stream.name != notification.sourceName) {
                service.rename(NotificationPlatform.TWITCH, stream.userId, stream.name)
            }
            publisher.publish(guild, notification.copy(sourceName = stream.name), content(stream))
        }
    }

    private suspend fun endStreams(
        open: List<NotificationService.OpenPost>, live: Map<String, TwitchApi.LiveStream>, findGuild: (Long) -> Guild?
    ) {
        seen.keys.retainAll(open.mapTo(hashSetOf()) { it.id })
        for (post in open) {
            if (live[post.notification.sourceId]?.id == post.contentId) {
                seen[post.id] = Seen(Instant.now(), 0)
                continue
            }
            // Twitch sometimes leaves out running streams for a moment.
            val last = seen[post.id]
            if (last != null && ++last.misses < MISSES_UNTIL_ENDED) continue
            val guild = findGuild(post.notification.guildId) ?: continue
            logger.debug { "Stream ${post.contentId} ended" }
            // Without having seen it, the bot was offline and does not know how long it lasted.
            val duration = last?.let { Duration.between(post.startedAt, it.at) }
            publisher.streamEnded(guild, post, duration)
        }
    }

    private fun content(stream: TwitchApi.LiveStream) = Content(
        id = stream.id,
        title = stream.title,
        url = "https://www.twitch.tv/${stream.login}",
        // The time keeps Discord from showing the cached picture of an earlier stream.
        imageUrl = "https://static-cdn.jtvnw.net/previews-ttv/live_user_${stream.login}-1280x720.jpg" +
            "?t=${Instant.now().epochSecond}",
        publishedAt = stream.startedAt,
        game = stream.game
    )

    private companion object {
        const val MISSES_UNTIL_ENDED = 3
    }
}
