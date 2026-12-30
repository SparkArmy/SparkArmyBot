package de.sparkarmy.jda.listener

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.timer
import de.sparkarmy.service.retention.GuildRetentionService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.events.InjectedJDAEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.events.guild.GuildLeaveEvent
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger {}

/** Added: deletes the data of servers some time after the bot left them, see [GuildRetentionService]. */
@BService
class GuildRetentionListener(private val service: GuildRetentionService) {

    private val scope = newCoroutineScope<GuildRetentionListener>()

    /** Not fired if a server is only unavailable because of an outage. */
    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onLeave(event: GuildLeaveEvent) = service.markLeft(event.guild.idLong)

    /** Fired once, also with several shards. The delay leaves time to load all servers first. */
    @BEventListener
    fun onStart(event: InjectedJDAEvent) {
        val jda = event.jda
        scope.timer(CHECK_INTERVAL, startDelay = START_DELAY) {
            deleteExpired(jda.shardManager?.shards ?: listOf(jda))
        }
    }

    private suspend fun deleteExpired(shards: List<JDA>) {
        try {
            // Otherwise a server the bot is in could look as if it was not.
            if (shards.any { it.status != JDA.Status.CONNECTED }) return
            service.deleteExpired { id -> shards.any { it.getGuildById(id) != null || it.isUnavailable(id) } }
        } catch (e: Exception) {
            // The timer stops for good if this is thrown.
            if (e is CancellationException) throw e
            logger.error(e) { "Failed to look for servers whose data has to be deleted" }
        }
    }

    private companion object {
        val CHECK_INTERVAL = 6.hours
        val START_DELAY = 10.minutes
    }
}
