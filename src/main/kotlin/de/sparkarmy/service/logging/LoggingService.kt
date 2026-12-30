package de.sparkarmy.service.logging

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.entity.GuildLogChannelEntity
import de.sparkarmy.database.table.GuildLogChannels
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val log = KotlinLogging.logger { }

@BService
class LoggingService(private val dbContext: DBContext) {

    suspend fun setLogChannel(
        guildId: Long,
        channelId: Long,
        type: LogChannelType = LogChannelType.GENERAL
    ) {
        saveLogChannel(guildId, channelId, type)
        // Added: after the commit, otherwise the old value could be loaded again.
        invalidate()
    }

    private suspend fun saveLogChannel(guildId: Long, channelId: Long, type: LogChannelType) = dbContext.doTransaction {
        val existing = GuildLogChannelEntity.find {
            (GuildLogChannels.guildId eq guildId) and
                (GuildLogChannels.type eq type.ordinal)
        }.firstOrNull()

        if (existing != null) {
            existing.channelId = channelId
        } else {
            GuildLogChannelEntity.new {
                this.guildId = guildId
                this.channelId = channelId
                this.type = type.ordinal
            }
        }
    }

    suspend fun removeLogChannel(
        guildId: Long,
        type: LogChannelType = LogChannelType.GENERAL
    ) {
        dbContext.doTransaction {
            GuildLogChannelEntity.find {
                (GuildLogChannels.guildId eq guildId) and
                    (GuildLogChannels.type eq type.ordinal)
            }.forEach { it.delete() }
        }
        // Added: see setLogChannel.
        invalidate()
    }

    suspend fun getLogChannel(
        guildId: Long,
        type: LogChannelType = LogChannelType.GENERAL
    ): Long? = settings(guildId).channels[type]

    /**
     * Added: all log channels of a guild, or none if it does not have the LOGGING feature.
     * For logs which are only about logging, unlike e.g. those of the catch zone.
     */
    suspend fun getActiveChannels(guildId: Long): Map<LogChannelType, Long> =
        settings(guildId).let { if (it.enabled) it.channels else emptyMap() }

    // Added: kept in memory, as they are needed for every message and there are only 2 database
    // connections. The TTL makes a feature bit changed directly in the database take effect.
    private class Settings(
        val enabled: Boolean,
        val channels: Map<LogChannelType, Long>,
        val version: Long,
        val loadedAt: TimeSource.Monotonic.ValueTimeMark
    )

    internal var cacheTtl = 60.seconds
    private val cacheVersion = AtomicLong()
    private val cache = ConcurrentHashMap<Long, Settings>()
    private val loadMutex = Mutex()

    private fun cached(guildId: Long): Settings? =
        cache[guildId]?.takeIf { it.version == cacheVersion.get() && it.loadedAt.elapsedNow() < cacheTtl }

    private suspend fun settings(guildId: Long): Settings = cached(guildId) ?: loadMutex.withLock {
        cached(guildId) ?: run {
            // Read the version before querying: a change during the load marks the result stale.
            val version = cacheVersion.get()
            load(guildId, version).also { cache[guildId] = it }
        }
    }

    private suspend fun load(guildId: Long, version: Long): Settings = dbContext.doTransaction {
        val channels = GuildLogChannelEntity.find { GuildLogChannels.guildId eq guildId }
            .mapNotNull { row -> LogChannelType.entries.getOrNull(row.type)?.let { it to row.channelId } }
            .toMap()
        val enabled = Guild.findById(guildId)?.guildFeatures?.contains(GuildFeature.LOGGING) == true
        Settings(enabled, channels, version, TimeSource.Monotonic.markNow())
    }

    // Changed: also called by /features, so that turning the feature on or off takes effect at once.
    fun invalidate() {
        cacheVersion.incrementAndGet()
    }
}
