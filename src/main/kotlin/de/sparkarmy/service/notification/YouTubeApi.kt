package de.sparkarmy.service.notification

import com.fasterxml.jackson.databind.JsonNode
import de.sparkarmy.config.Config
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.core.utils.DefaultObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

private val logger = KotlinLogging.logger {}

/**
 * Added: finds the channel an admin means. With `apiKey` in config.json also by @name and with a
 * reliable check whether it exists, otherwise only by its id.
 */
@BService
class YouTubeApi(config: Config) {

    sealed interface Result {
        /** [name] is null if it could not be looked up. */
        data class Found(val id: String, val name: String?) : Result
        data object NotFound : Result
        /** Names cannot be resolved without an API key. */
        data object IdNeeded : Result
        data object Failed : Result
    }

    private val apiKey = config.youtube?.apiKey?.ifBlank { null }
    private val client by lazy {
        HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NORMAL).build()
    }

    suspend fun findChannel(input: String): Result {
        val id = YouTubeFeed.findChannelId(input)
        if (apiKey == null) return if (id == null) Result.IdNeeded else Result.Found(id, nameFromFeed(id))

        val filter = if (id != null) "id=$id" else {
            val handle = findHandle(input) ?: return Result.NotFound
            "forHandle=" + URLEncoder.encode("@$handle", Charsets.UTF_8)
        }
        return try {
            // As a header, so the key does not show up in addresses and error messages.
            val response = get("https://www.googleapis.com/youtube/v3/channels?part=snippet&$filter", "X-Goog-Api-Key" to apiKey)
            if (response.statusCode() != 200) error("YouTube answered ${response.statusCode()}")
            read(DefaultObjectMapper.mapper.readTree(response.body()))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to look up a YouTube channel by the API: $e" }
            if (id == null) Result.Failed else Result.Found(id, nameFromFeed(id))
        }
    }

    /** YouTube sometimes answers with an error for channels which exist. */
    private suspend fun nameFromFeed(id: String): String? = try {
        val response = get("https://www.youtube.com/feeds/videos.xml?channel_id=$id")
        if (response.statusCode() == 200) YouTubeFeed.channelName(response.body()) else null
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        logger.info { "Could not look up the name of YouTube channel $id: $e" }
        null
    }

    private suspend fun get(url: String, vararg headers: Pair<String, String>): HttpResponse<ByteArray> {
        val request = HttpRequest.newBuilder(URI(url)).timeout(TIMEOUT)
        headers.forEach { (name, value) -> request.header(name, value) }
        return withContext(Dispatchers.IO) { client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray()) }
    }

    companion object {
        private val TIMEOUT = Duration.ofSeconds(10)
        private val HANDLE_IN_LINK = Regex("@([^/?#\\s@]{3,30})")
        private val HANDLE = Regex("[^/?#\\s@]{3,30}")

        /** `name` from `@name`, `name` or `https://www.youtube.com/@name/videos`. */
        internal fun findHandle(input: String): String? =
            HANDLE_IN_LINK.find(input)?.groupValues?.get(1) ?: input.trim().takeIf { HANDLE.matches(it) }

        internal fun read(answer: JsonNode): Result {
            val channel = answer.path("items").firstOrNull() ?: return Result.NotFound
            return Result.Found(channel.path("id").asText(), channel.path("snippet").path("title").asText().ifEmpty { null })
        }
    }
}
