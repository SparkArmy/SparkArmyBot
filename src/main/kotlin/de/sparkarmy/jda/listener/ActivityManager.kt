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
import kotlinx.coroutines.Job
import net.dv8tion.jda.api.JDA
import net.dv8tion.jda.api.entities.Activity
import net.dv8tion.jda.api.events.session.ReadyEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger {}

/** Shows one of the stored entries as the status of the bot and changes it from time to time. */
@BService
class ActivityManager(private val dbContext: DBContext) {

    private val scope = newCoroutineScope<ActivityManager>()

    private val started = AtomicBoolean()

    // Added: the running timer, which starts anew when an entry is shown by command.
    private var timer: Job? = null

    // Added: the entry which is shown right now.
    @Volatile
    private var shownId: Long? = null

    /** Added: a stored entry, for `/bot-status`. */
    data class Entry(val id: Long, val activity: BotActivity, val text: String, val url: String?)

    /** Added: why an entry is refused, with its localization key. */
    enum class Problem(val key: String) {
        EMPTY("bot_status.empty"),
        TOO_LONG("bot_status.too_long"),
        LINK_INVALID("bot_status.link_invalid"),
        LINK_NOT_ALLOWED("bot_status.link_not_allowed")
    }

    /**
     * Changed: starts a single timer for the whole bot, with the first shard that is ready. There
     * was one per server before, so a bot on many servers changed its status all the time, and the
     * timers got in each other's way when creating the default entry.
     */
    @BEventListener
    fun onReady(event: ReadyEvent) {
        if (!started.compareAndSet(false, true)) return
        startTimer(event.jda, 0.minutes)
    }

    @Synchronized
    private fun startTimer(jda: JDA, startDelay: Duration) {
        timer?.cancel()
        timer = scope.timer(INTERVAL, startDelay) { update(jda) }
    }

    /** Added: returns why Discord would not show the entry, or null if it is fine. */
    fun check(activity: BotActivity, text: String, url: String?): Problem? = when {
        text.isBlank() -> Problem.EMPTY
        text.trim().length > Activity.MAX_ACTIVITY_NAME_LENGTH -> Problem.TOO_LONG
        activity != BotActivity.STREAMING -> if (url != null) Problem.LINK_NOT_ALLOWED else null
        url == null || url.length > MAX_URL_LENGTH || !Activity.isValidStreamingUrl(url) -> Problem.LINK_INVALID
        else -> null
    }

    /** Added: stores an entry which passed [check] and returns its id. It may be picked from now on. */
    suspend fun add(jda: JDA, activity: BotActivity, text: String, url: String?): Long {
        val id = dbContext.doTransaction {
            BotStatus.new {
                status = text.trim()
                this.activity = activity
                this.url = url
            }.id.value
        }
        // The default entry is only meant for the time without others.
        if (shownId == DEFAULT_ID) show(jda, id)
        return id
    }

    /** Added: all entries except for the default one. */
    suspend fun entries(): List<Entry> = dbContext.doTransaction {
        BotStatus.all().filter { it.id.value != DEFAULT_ID }.sortedBy { it.id.value }.map { it.toEntry() }
    }

    /** Added: returns the removed entry, or null if there is none with this [id]. */
    suspend fun remove(jda: JDA, id: Long): Entry? {
        val removed = dbContext.doTransaction {
            if (id == DEFAULT_ID) return@doTransaction null
            BotStatus.findById(id)?.let { status -> status.toEntry().also { status.delete() } }
        }
        // It would stay visible for up to 10 minutes otherwise.
        if (removed != null && shownId == id) startTimer(jda, 0.minutes)
        return removed
    }

    /** Added: shows an entry right away, for the whole interval. Returns null if there is none with this [id]. */
    suspend fun show(jda: JDA, id: Long): Entry? {
        val entry = dbContext.doTransaction {
            if (id == DEFAULT_ID) null else BotStatus.findById(id)?.toEntry()
        } ?: return null
        val activity = entry.toActivity()
        startTimer(jda, INTERVAL)
        shownId = id
        setActivity(jda, activity)
        return entry
    }

    // Also used for shards which connect later.
    private fun setActivity(jda: JDA, activity: Activity) {
        jda.shardManager?.setActivity(activity) ?: jda.presence.setActivity(activity)
    }

    private fun BotStatus.toEntry() = Entry(id.value, activity, status, url)

    private fun Entry.toActivity(): Activity = when (activity) {
        BotActivity.STREAMING -> Activity.streaming(text, url)
        else -> Activity.of(Activity.ActivityType.fromKey(activity.offset - 1), text)
    }

    private suspend fun update(jda: JDA) {
        // Added: the timer stops for good if an error is thrown.
        try {
            setActivity(jda, next())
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
        shownId = entry.id.value
        entry.toEntry().toActivity()
    }

    private companion object {
        const val DEFAULT_ID = 0L
        val INTERVAL = 10.minutes
        const val MAX_URL_LENGTH = 200
    }
}
