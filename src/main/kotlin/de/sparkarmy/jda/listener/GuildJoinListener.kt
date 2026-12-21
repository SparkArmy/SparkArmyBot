package de.sparkarmy.jda.listener

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import net.dv8tion.jda.api.events.guild.GuildJoinEvent

private val logger = KotlinLogging.logger {}

@BService
class GuildJoinListener(
    private val dbContext: DBContext,
    private val guildCacheView: GuildCacheView,
) {

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onGuildJoin(
        event: GuildJoinEvent,
    ) {
        val guild = event.guild

        dbContext.doTransaction {
            guildCacheView.save(guild)
        }

        val systemChannel = guild.systemChannel
        if (systemChannel != null) {
            val text = "Bot joined"
            systemChannel.sendMessage(text).queue()
        } else {
            logger.warn { "No system channel found for guild ${guild.id} (${guild.name}), skipping welcome message" }
        }
    }
}
