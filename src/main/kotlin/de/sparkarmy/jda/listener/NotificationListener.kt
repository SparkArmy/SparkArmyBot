package de.sparkarmy.jda.listener

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.timer
import de.sparkarmy.service.notification.NotificationService
import de.sparkarmy.service.notification.TwitchWatcher
import de.sparkarmy.service.notification.YouTubeHub
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.events.InjectedJDAEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.entities.Guild
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val logger = KotlinLogging.logger {}

/** Added: starts everything which looks for new videos and streams. */
@BService
class NotificationListener(
    private val service: NotificationService,
    private val hub: YouTubeHub,
    private val watcher: TwitchWatcher
) {

    private val scope = newCoroutineScope<NotificationListener>()

    /** Fired once, also with several shards. */
    @BEventListener
    fun onStart(event: InjectedJDAEvent) {
        val jda = event.jda
        val findGuild: (Long) -> Guild? = { jda.shardManager?.getGuildById(it) ?: jda.getGuildById(it) }

        // Without the server, the hub could not confirm any subscription.
        val hubRunning = hub.start(findGuild) != null
        scope.timer(15.minutes, startDelay = 30.seconds) {
            attempt("update the YouTube subscriptions") { if (hubRunning) hub.updateSubscriptions() }
            attempt("clean up old notifications") { service.cleanUp() }
        }
        scope.timer(1.minutes, startDelay = 30.seconds) {
            attempt("check Twitch") { watcher.check(findGuild) }
        }
    }

    /** A timer stops for good if anything is thrown. */
    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to $what: ${generateSequence<Throwable>(e) { it.cause }.last()}" }
        }
    }
}
