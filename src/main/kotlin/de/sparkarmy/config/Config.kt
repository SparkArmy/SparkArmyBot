package de.sparkarmy.config

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.module.kotlin.readValue
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.core.utils.DefaultObjectMapper
import io.github.oshai.kotlinlogging.KotlinLogging
import java.nio.file.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.readText

data class Discord(
    val clientId: String,
    val token: String,
    val secret: String,
    val redirect: String,
    /**
     * Added: whether the bot asks for the privileged intent MESSAGE_CONTENT, to show texts in the
     * message log. Off by default: Discord refuses the connection if the intent is not enabled in
     * the Developer Portal, and has to approve it for bots with 10,000 users or more.
     */
    val messageContent: Boolean = false,
    /** Added: the only server with `/bot-status`. Nobody gets the command without it. */
    val developerGuildId: Long? = null,
)

data class Database(
    val host: String,
    val database: String,
    val schema: String,
    val port: Int,
    val username: String,
    val password: String,
)

/** Added: for notifications about new videos. YouTube is off without this block. */
data class YouTube(
    /** Public HTTPS address which is forwarded to [port], e.g. `https://example.org/youtube`. */
    val publicUrl: String,
    val port: Int,
    /** Only reachable from the same machine by default; `0.0.0.0` if the reverse proxy runs elsewhere. */
    val bindAddress: String = "127.0.0.1",
    /** Optional, for finding channels by @name and checking that they exist. */
    val apiKey: String? = null,
) {
    // The generated one would show the key.
    override fun toString() = "YouTube(publicUrl=$publicUrl, port=$port, bindAddress=$bindAddress)"
}

/** Added: for notifications about streams, from https://dev.twitch.tv/console. Off without this block. */
data class Twitch(
    val clientId: String,
    val clientSecret: String,
) {
    override fun toString() = "Twitch(clientId=$clientId)"
}

/**
 * Root of config.json.
 *
 * Unknown properties are ignored: the unused `features` block (encryptionSecret) was removed
 * until something needs it, and existing config files which still contain it must keep loading.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
data class Config(
    @get:BService
    val discord: Discord,
    @get:BService
    val database: Database,
    // Added: both optional
    val youtube: YouTube? = null,
    val twitch: Twitch? = null,
) {
    companion object {
        private val logger = KotlinLogging.logger {}

        private val configFilePath : Path = Environment.configFolder.resolve("config.json")

        @get:BService
        @Suppress("unused") val instance: Config by lazy {
            logger.info { "Loading configuration at ${configFilePath.absolutePathString()}" }

            return@lazy DefaultObjectMapper.mapper.readValue(configFilePath.readText())
        }
    }
}