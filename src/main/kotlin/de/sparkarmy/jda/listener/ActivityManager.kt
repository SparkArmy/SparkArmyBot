package de.sparkarmy.jda.listener

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.timer
import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.BotStatus
import de.sparkarmy.model.BotActivity
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.events.session.ReadyEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger {}

/** Shows one of the stored entries as the status of the bot and changes it from time to time. */
@BService
class ActivityManager(private val dbContext: DBContext) {

    private val scope = newCoroutineScope<ActivityManager>()

    private val started = AtomicBoolean()

    /**
     * Changed: starts a single timer for the whole bot, with the first shard that is ready. There
     * was one per server before, so a bot on many servers changed its status all the time, and the
     * timers got in each other's way when creating the default entry.
     */
    @BEventListener
    fun onReady(event: ReadyEvent) {
        if (!started.compareAndSet(false, true)) return
        val jda = event.jda
        scope.timer(INTERVAL, startDelay = 0.minutes) { update(jda) }
    }

    private suspend fun update(jda: JDA) {
        // Added: the timer stops for good if an error is thrown.
        try {
            val activity = next()
            // Also used for shards which connect later.
            jda.shardManager?.setActivity(activity) ?: jda.presence.setActivity(activity)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.error(e) { "Failed to change the status of the bot" }
        }
    }

    /**
     * Changed: picks among the existing entries. A random number was used as the id before, which
     * found nothing after an entry had been deleted. The default entry is only used without others.
     */
    internal suspend fun next(): Activity = dbContext.doTransaction {
        val entries = BotStatus.all().toList()
        val entry = entries.filter { it.id.value != DEFAULT_ID }.randomOrNull()
            ?: entries.firstOrNull()
            ?: BotStatus.new(DEFAULT_ID) {
                status = "Music"
                activity = BotActivity.LISTENING
            }
        when (val activity = entry.activity) {
            BotActivity.STREAMING -> Activity.streaming(entry.status, entry.url)
            else -> Activity.of(Activity.ActivityType.fromKey(activity.offset - 1), entry.status)
        }
    }

    private companion object {
        const val DEFAULT_ID = 0L
        val INTERVAL = 10.minutes
    }
}
