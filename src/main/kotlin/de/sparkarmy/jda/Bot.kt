package de.sparkarmy.jda

import de.sparkarmy.config.Config
import io.github.freya022.botcommands.api.core.JDAService
import io.github.freya022.botcommands.api.core.defaultSharded
import io.github.freya022.botcommands.api.core.events.BReadyEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.core.utils.enumSetOf
import net.dv8tion.jda.api.hooks.IEventManager
import net.dv8tion.jda.api.requests.GatewayIntent
import net.dv8tion.jda.api.utils.ChunkingFilter
import net.dv8tion.jda.api.utils.MemberCachePolicy
import net.dv8tion.jda.api.utils.cache.CacheFlag

/**
 * Service to start JDA at the appropriate time
 */

@Suppress("unused")
@BService()
class Bot(private val config: Config) : JDAService() {
    // Added: MESSAGE_CONTENT for the message log, only if configured. The defaults include reactions.
    override val intents: Set<GatewayIntent> =
        defaultIntents(GatewayIntent.GUILD_MEMBERS, GatewayIntent.GUILD_MESSAGES).apply {
            if (config.discord.messageContent) add(GatewayIntent.MESSAGE_CONTENT)
        }

    override val cacheFlags: Set<CacheFlag> = enumSetOf()


    override fun createJDA(event: BReadyEvent, eventManager: IEventManager) {
        defaultSharded(
            token = config.discord.token,
            // Added: name changes are only reported for cached members, so all of them are loaded.
            memberCachePolicy = MemberCachePolicy.ALL,
            chunkingFilter = ChunkingFilter.ALL,
        ) {
            // Added: one event for messages deleted at once, which are logged as one message.
            setBulkDeleteSplittingEnabled(false)
        }
    }
}