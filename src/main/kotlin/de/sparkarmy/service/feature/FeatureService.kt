package de.sparkarmy.service.feature

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.enumSetOf
import de.sparkarmy.database.entity.FeatureReleaseEntity
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.FeatureReleases
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.honeypot.HoneypotService
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.eq
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger { }

/**
 * Added: turns the features of a server on and off while the bot is running, for /features.
 *
 * Every change sends the commands of the server to Discord, which only accepts a limited number a
 * day. Each server can therefore only do so [MAX_RELEASES] times within [PERIOD]. That is stored,
 * so a restart of the bot does not reset it.
 */
@BService
class FeatureService(
    private val dbContext: DBContext,
    private val loggingService: LoggingService,
    private val honeypotService: HoneypotService,
    private val messageCache: MessageCache
) {

    /** @property nextAt when the next change is possible, null if it is right now */
    data class State(val active: Set<GuildFeature>, val remaining: Int, val nextAt: Instant?)

    enum class Result {
        RELEASED,
        UNCHANGED,
        /** Somebody else changed the features since they were shown. */
        OUTDATED,
        LIMIT_REACHED,
        /** Another change of this server is still being sent to Discord. */
        BUSY,
        /** Discord did not accept the commands, everything is as before. */
        FAILED
    }

    internal var now: () -> Instant = Instant::now

    // Servers whose commands are being updated.
    private val running: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    suspend fun isActive(guildId: Long, feature: GuildFeature): Boolean = dbContext.doTransaction {
        Guild.findById(guildId)?.guildFeatures?.contains(feature) == true
    }

    /** Added: whether at least one of [features] is active. */
    suspend fun isAnyActive(guildId: Long, features: Set<GuildFeature>): Boolean = dbContext.doTransaction {
        Guild.findById(guildId)?.guildFeatures?.any { it in features } == true
    }

    suspend fun state(guildId: Long): State = dbContext.doTransaction {
        val releases = countedReleases(guildId)
        val remaining = (MAX_RELEASES - releases.size).coerceAtLeast(0)
        State(
            active = configurable(Guild.findById(guildId)),
            remaining = remaining,
            nextAt = if (remaining > 0) null else releases[releases.size - MAX_RELEASES].plus(PERIOD)
        )
    }

    /**
     * Saves [wanted] and calls [updateCommands], which returns whether it worked. If not, the
     * former features are restored and the attempt does not count.
     *
     * @param shown the features which were active when the user started choosing
     */
    suspend fun release(
        guildId: Long,
        shown: Set<GuildFeature>,
        wanted: Set<GuildFeature>,
        updateCommands: suspend () -> Boolean
    ): Result {
        if (!running.add(guildId)) return Result.BUSY
        try {
            var releaseId = 0L
            val refused = dbContext.doTransaction {
                val guild = Guild.findById(guildId)
                when {
                    guild == null || configurable(guild) != shown -> Result.OUTDATED
                    wanted == shown -> Result.UNCHANGED
                    countedReleases(guildId).size >= MAX_RELEASES -> Result.LIMIT_REACHED
                    else -> {
                        deleteOldReleases(guildId)
                        // The commands read the features from the database, so these are saved first.
                        save(guild, wanted)
                        releaseId = FeatureReleaseEntity.new {
                            this.guildId = guildId
                            releasedAt = now().toEpochMilli()
                        }.also { it.flush() }.id.value
                        null
                    }
                }
            }
            if (refused != null) return refused

            if (!attempt(guildId, updateCommands)) {
                dbContext.doTransaction {
                    Guild.findById(guildId)?.let { save(it, shown) }
                    FeatureReleaseEntity.findById(releaseId)?.delete()
                }
                // Some of the commands may have been changed already.
                attempt(guildId, updateCommands)
                return Result.FAILED
            }

            loggingService.invalidate()
            honeypotService.invalidate()
            // Without the log there is no reason to keep the messages any longer.
            if (GuildFeature.LOGGING !in wanted) messageCache.removeGuild(guildId)
            return Result.RELEASED
        } finally {
            running.remove(guildId)
        }
    }

    private suspend fun attempt(guildId: Long, updateCommands: suspend () -> Boolean): Boolean = try {
        updateCommands()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        logger.error(e) { "Failed to update the commands of guild $guildId" }
        false
    }

    /** Keeps features which cannot be chosen as they are. */
    private fun save(guild: Guild, wanted: Set<GuildFeature>) {
        guild.guildFeatures = enumSetOf<GuildFeature>().apply {
            addAll(guild.guildFeatures.orEmpty() - GuildFeature.CONFIGURABLE.toSet())
            addAll(wanted.filter { it in GuildFeature.CONFIGURABLE })
        }
    }

    private fun configurable(guild: Guild?): Set<GuildFeature> =
        guild?.guildFeatures.orEmpty().filterTo(linkedSetOf()) { it in GuildFeature.CONFIGURABLE }

    /** Oldest first. */
    private fun countedReleases(guildId: Long): List<Instant> =
        releases(guildId).map { Instant.ofEpochMilli(it.releasedAt) }.filter(::counts).sorted()

    private fun deleteOldReleases(guildId: Long) =
        releases(guildId).filterNot { counts(Instant.ofEpochMilli(it.releasedAt)) }.forEach { it.delete() }

    private fun counts(releasedAt: Instant) = releasedAt.plus(PERIOD).isAfter(now())

    private fun releases(guildId: Long) =
        FeatureReleaseEntity.find { FeatureReleases.guildId eq guildId }.toList()

    companion object {
        const val MAX_RELEASES = 2
        val PERIOD: Duration = Duration.ofHours(24)
    }
}
