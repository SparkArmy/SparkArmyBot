package de.sparkarmy.service.notification

import com.github.twitch4j.helix.TwitchHelix
import com.github.twitch4j.helix.TwitchHelixBuilder
import de.sparkarmy.config.Config
import io.github.freya022.botcommands.api.core.service.annotations.BService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/** Added: the two requests to Twitch the bot needs. Off without the block `twitch` in config.json. */
@BService
class TwitchApi(private val config: Config) {

    data class Streamer(val id: String, val name: String)

    data class LiveStream(
        val id: String,
        val userId: String,
        val login: String,
        val name: String,
        val title: String,
        val game: String?,
        val startedAt: Instant
    )

    val isConfigured: Boolean get() = config.twitch != null

    // Fetches and renews the app token by itself.
    private val helix: TwitchHelix by lazy {
        val settings = checkNotNull(config.twitch) { "Twitch is not configured" }
        TwitchHelixBuilder.builder().withClientId(settings.clientId).withClientSecret(settings.clientSecret).build()
    }

    /** Null if there is nobody called [login]. */
    suspend fun findStreamer(login: String): Streamer? = withContext(Dispatchers.IO) {
        helix.getUsers(null, null, listOf(login)).execute().users.firstOrNull()?.let { Streamer(it.id, it.displayName) }
    }

    /** Those of [userIds] who are live, by user id. */
    suspend fun findLive(userIds: Collection<String>): Map<String, LiveStream> = withContext(Dispatchers.IO) {
        userIds.distinct().chunked(MAX_PER_REQUEST).flatMap { ids ->
            helix.getStreams(null, null, null, MAX_PER_REQUEST, null, null, ids, null).execute().streams
        }.associate {
            it.userId to LiveStream(it.id, it.userId, it.userLogin, it.userName, it.title.orEmpty(), it.gameName, it.startedAtInstant)
        }
    }

    companion object {
        /** Limit of Twitch. */
        private const val MAX_PER_REQUEST = 100
        private val LOGIN = Regex("(?:(?:https?://)?(?:www\\.|m\\.)?twitch\\.tv/|@)?([A-Za-z0-9_]{3,25})(?:[/?].*)?")

        /** Name of a streamer from a name or link. */
        fun findLogin(input: String): String? = LOGIN.matchEntire(input.trim())?.groupValues?.get(1)?.lowercase()
    }
}
