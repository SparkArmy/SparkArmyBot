package de.sparkarmy.service.abuse

import com.github.benmanes.caffeine.cache.Caffeine
import io.github.freya022.botcommands.api.core.service.annotations.BService
import java.time.Duration

/**
 * Added: limits how many commands and buttons may be used within [PERIOD], so that one server
 * cannot slow the bot down for all others.
 *
 * There is a limit for each user as well, otherwise a single user could use up the one of the
 * server and lock out everybody else. Refused attempts do not count, so the wait never gets longer.
 *
 * Only in memory: nothing about the use is stored, and it is forgotten after [PERIOD].
 */
@BService
class UsageLimiter {

    /** When something was used, oldest first. Never longer than the limit. */
    private class Usage {
        val times = ArrayDeque<Long>()

        fun forgetBefore(time: Long) {
            // Compared by difference, as nanoTime may overflow.
            while (times.isNotEmpty() && times.first() - time <= 0) times.removeFirst()
        }
    }

    internal var nanoTime: () -> Long = System::nanoTime

    private val users = usages()
    private val guilds = usages()

    private fun usages() = Caffeine.newBuilder().expireAfterAccess(PERIOD).build<Long, Usage>()

    /**
     * Counts one use and returns null, or returns how long to wait if a limit is reached.
     *
     * @param guildId null if the limit of the server does not apply
     */
    @Synchronized
    fun use(userId: Long, guildId: Long?): Duration? {
        val now = nanoTime()
        val user = users.get(userId) { Usage() }
        val guild = guildId?.let { id -> guilds.get(id) { Usage() } }

        val wait = listOfNotNull(wait(user, MAX_PER_USER, now), guild?.let { wait(it, MAX_PER_GUILD, now) }).maxOrNull()
        if (wait != null) return wait

        user.times.addLast(now)
        guild?.times?.addLast(now)
        return null
    }

    private fun wait(usage: Usage, max: Int, now: Long): Duration? {
        usage.forgetBefore(now - PERIOD.toNanos())
        if (usage.times.size < max) return null
        return Duration.ofNanos(usage.times.first() + PERIOD.toNanos() - now)
    }

    companion object {
        const val MAX_PER_USER = 10
        const val MAX_PER_GUILD = 100
        val PERIOD: Duration = Duration.ofSeconds(30)
    }
}
