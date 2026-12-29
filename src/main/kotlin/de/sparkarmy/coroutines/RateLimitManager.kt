package de.sparkarmy.coroutines

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Rate-limit manager for outgoing Discord API calls.
 *
 * Serializes moderation requests per guild so that a single busy guild cannot exhaust
 * Discord's global rate-limit buckets; different guilds run concurrently. There is no
 * per-minute limit, as it would drop actions during a raid.
 *
 * Changed: the single shared queue with its background worker (and the duplicate
 * `startWorker`) was replaced by one mutex per guild. The old worker ran all guilds one
 * after another and swallowed failures, so callers could not know whether an action worked.
 *
 * Usage:
 *   RateLimitManager.enqueue(guildId) {
 *       // suspending Discord API call
 *       channel.sendMessage("Hello").await()
 *   }
 */
object RateLimitManager {

    // One entry per guild ever seen, therefore bounded by the number of guilds.
    private val guildMutexes = ConcurrentHashMap<Long, Mutex>()

    /**
     * Runs [block] in the caller's coroutine once all earlier blocks of the same guild finished
     * (first come, first served), and returns its result.
     *
     * Exceptions, including cancellation, are passed on to the caller. Not reentrant:
     * do not call this again for the same guild from within [block].
     */
    suspend fun <T> enqueue(guildId: Long, block: suspend () -> T): T =
        guildMutexes.computeIfAbsent(guildId) { Mutex() }.withLock { block() }
}
