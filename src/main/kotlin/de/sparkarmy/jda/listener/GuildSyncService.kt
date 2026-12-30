package de.sparkarmy.jda.listener

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.session.ReadyEvent

private val logger = KotlinLogging.logger {}

@BService
class GuildSyncService(
    private val dbContext: DBContext,
    private val guildCacheView: GuildCacheView,
) {

    // Changed: ReadyEvent is fired once. GuildReadyEvent is fired for every server, and each time all
    // of them were saved. Without timeout, as many servers may take longer than the default 10 seconds.
    @BEventListener(mode = BEventListener.RunMode.ASYNC, timeout = -1)
    suspend fun onReady(event: ReadyEvent) {
        val jda = event.jda
        val guilds = jda.getGuilds()
        logger.info { "Starting guild reconciliation for ${guilds.size} guild(s)" }

        var synced = 0
        for (guild in guilds) {
            // Added: a server which cannot be saved does not stop the others.
            try {
                dbContext.doTransaction {
                    guildCacheView.save(guild)
                }
                synced++
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to save guild ${guild.id}: $e" }
            }
        }

        // Pterodactyl waits for this message to show the bot as started.
        logger.info { "Guild reconciliation completed: $synced guild(s) synced" }
    }
}
