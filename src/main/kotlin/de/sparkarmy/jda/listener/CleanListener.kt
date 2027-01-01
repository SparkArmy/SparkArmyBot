package de.sparkarmy.jda.listener

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.timer
import de.sparkarmy.service.clean.CleanManager
import de.sparkarmy.service.clean.CleanService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.events.InjectedJDAEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger {}

/** Added: empties the channels which have a schedule. */
@BService
class CleanListener(private val manager: CleanManager, private val service: CleanService) {

    private val scope = newCoroutineScope<CleanListener>()

    /** Fired once, also with several shards. */
    @BEventListener
    fun onStart(event: InjectedJDAEvent) {
        val jda = event.jda
        scope.timer(10.minutes, startDelay = 2.minutes) {
            try {
                manager.runDue { jda.shardManager?.getGuildById(it) ?: jda.getGuildById(it) }
            } catch (e: Exception) {
                // A timer stops for good if anything is thrown.
                if (e is CancellationException) throw e
                logger.warn { "Failed to run the clean schedules: $e" }
            }
        }
    }

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onChannelDelete(event: ChannelDeleteEvent) {
        if (event.isFromGuild) service.removeChannel(event.channel.idLong)
    }
}
