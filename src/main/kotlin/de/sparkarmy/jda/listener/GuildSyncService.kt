package de.sparkarmy.jda.listener

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import net.dv8tion.jda.api.events.guild.GuildReadyEvent

private val logger = KotlinLogging.logger {}

@BService
class GuildSyncService(
    private val dbContext: DBContext,
    private val guildCacheView: GuildCacheView,
) {

    @BEventListener(mode = BEventListener.RunMode.ASYNC)
    suspend fun onReady(event: GuildReadyEvent) {
        val jda = event.jda
        val guilds = jda.getGuilds()
        logger.info { "Starting guild reconciliation for ${guilds.size} guild(s)" }

        var synced = 0
        for (guild in guilds) {
            dbContext.doTransaction {
                guildCacheView.save(guild)
            }
            synced++
        }

        logger.info { "Guild reconciliation completed: $synced guild(s) synced" }
    }
}
