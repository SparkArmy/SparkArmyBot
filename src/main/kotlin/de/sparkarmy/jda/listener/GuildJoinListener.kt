package de.sparkarmy.jda.listener

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.retention.GuildRetentionService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.events.guild.GuildJoinEvent

private val logger = KotlinLogging.logger {}

@BService
class GuildJoinListener(
    private val dbContext: DBContext,
    private val guildCacheView: GuildCacheView,
    private val loggingService: LoggingService,
    private val retention: GuildRetentionService,
) {

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onGuildJoin(event: GuildJoinEvent) {
        val guild = event.guild

        dbContext.doTransaction {
            guildCacheView.save(guild)
        }
        // Added: the data of a server the bot returned to is kept.
        retention.markPresent(guild.idLong)

        val channel = resolveNotificationChannel(guild)
        if (channel == null) {
            logger.warn { "No text channel available for guild ${guild.id} (${guild.name}), skipping welcome message and GDPR channel registration" }
            return
        }

        // Changed: raw strings have no escapes, the former "\u00f6" and "\`" appeared literally.
        // The hint names the GDPR type, which /logging can set now.
        val text = """
            **Spark Army Bot hat sich eingefügt!**
            Ich poste DSGVO-Löschanfragen und weitere Benachrichtigungen in diesem Kanal.
            Admins können den Kanal später mit `/logging set-channel` (Typ GDPR) ändern.
        """.trimIndent()

        // Attempt to send the welcome/config message. Failure must not prevent
        // persisting the channel as the guild's GDPR log channel.
        channel.sendMessage(text).queue({ },
            { logger.warn { "Failed to send welcome message to channel ${channel.id} in guild ${guild.id}: $it" } })

        // Changed: a channel configured before the bot left and rejoined is kept.
        // Changed: no transaction around both, the cache of LoggingService relies on its own.
        if (loggingService.getLogChannel(guild.idLong, LogChannelType.GDPR) == null) {
            loggingService.setLogChannel(guild.idLong, channel.idLong, LogChannelType.GDPR)
        }
    }

    /**
     * Prefers [Guild.getSystemChannel], otherwise returns the first text channel
     * the bot can send messages in. Null if none is usable.
     */
    private fun resolveNotificationChannel(guild: Guild): TextChannel? {
        // Changed: only if the bot can write there. Sending threw an error otherwise, and no GDPR
        // channel was saved. canTalk also checks if the bot can see the channel.
        guild.systemChannel?.takeIf { it.canTalk() }?.let { return it }
        return guild.textChannels.firstOrNull { it.canTalk() }
    }
}
