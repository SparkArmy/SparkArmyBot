package de.sparkarmy.jda.listener

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.timer
import de.sparkarmy.service.punishment.PunishmentExecutor
import de.sparkarmy.service.punishment.PunishmentService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.events.InjectedJDAEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.events.guild.member.GuildMemberJoinEvent
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val logger = KotlinLogging.logger {}

/** Added: ends temporary punishments and restores the roles of punished members who rejoin. */
@BService
class PunishmentListener(
    private val service: PunishmentService,
    private val executor: PunishmentExecutor
) {

    private val scope = newCoroutineScope<PunishmentListener>()

    // Punishments which could not be ended, e.g. for lack of permission, with the time to retry.
    // Only used by the job below, which never runs twice at once.
    private val retryAt = HashMap<Long, Long>()

    /** Fired once, also with several shards. The due times are stored, so restarts do not matter. */
    @BEventListener
    fun onStart(event: InjectedJDAEvent) {
        val jda = event.jda
        scope.timer(CHECK_INTERVAL) {
            endDuePunishments { jda.shardManager?.getGuildById(it) ?: jda.getGuildById(it) }
        }
    }

    internal suspend fun endDuePunishments(findGuild: (Long) -> Guild?) {
        try {
            val now = System.currentTimeMillis()
            val due = service.findDue()
            // Forgiven or deleted in the meantime.
            retryAt.keys.retainAll(due.mapTo(hashSetOf()) { it.id.value })

            for (row in due) {
                val id = row.id.value
                if ((retryAt[id] ?: 0L) > now) continue
                // Still loading, or the bot left the server.
                val guild = findGuild(row.guildId) ?: continue
                try {
                    executor.expire(guild, row)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    retryAt[id] = now + RETRY_DELAY.inWholeMilliseconds
                    logger.warn { "Failed to end punishment $id in guild ${row.guildId}, trying again in $RETRY_DELAY: $e" }
                }
            }
        } catch (e: Exception) {
            // The timer stops for good if this is thrown.
            if (e is CancellationException) throw e
            logger.error(e) { "Failed to look for expired punishments" }
        }
    }

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onJoin(event: GuildMemberJoinEvent) = executor.restoreRoles(event.guild, event.user.idLong)

    private companion object {
        val CHECK_INTERVAL = 30.seconds
        val RETRY_DELAY = 10.minutes
    }
}
