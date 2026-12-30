package de.sparkarmy.jda.listener

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.service.retention.GuildRetentionService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.session.ReadyEvent
import net.dv8tion.jda.api.utils.MiscUtil

private val logger = KotlinLogging.logger {}

@BService
class GuildSyncService(
    private val dbContext: DBContext,
    private val guildCacheView: GuildCacheView,
    private val retention: GuildRetentionService,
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

        // Added: servers which were left while the bot was offline are deleted later as well.
        try {
            val present = guilds.mapTo(hashSetOf()) { it.idLong }
            jda.unavailableGuilds.mapTo(present) { it.toLong() }
            val shard = jda.shardInfo
            retention.reconcile(present) { MiscUtil.getShardForGuild(it, shard.shardTotal) == shard.shardId }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to look for servers the bot left: $e" }
        }

        // Pterodactyl waits for this message to show the bot as started.
        logger.info { "Guild reconciliation completed: $synced guild(s) synced" }
    }
}
