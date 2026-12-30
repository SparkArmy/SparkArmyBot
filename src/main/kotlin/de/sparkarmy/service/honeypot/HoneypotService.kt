package de.sparkarmy.service.honeypot

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.entity.HoneypotConfigEntity
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.database.table.HoneypotConfigs
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.honeypot.HoneypotAction
import io.github.freya022.botcommands.api.core.service.annotations.BService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Persistence and lookup of honeypot channel configurations.
 *
 * Every lookup by channel is scoped to a guild, so one server can never read or change
 * the honeypots of another one. Active configurations are cached in memory because the
 * message listener asks for them on every single guild message.
 */
// Added: without @BService neither the command nor the listener could get this dependency injected.
@BService
class HoneypotService(private val dbContext: DBContext) {

    /** Detached copy of one configuration row, safe to use outside a transaction. */
    data class ConfigDto(
        val guildId: Long,
        val channelId: Long,
        val content: String,
        val imageUrl: String?,
        val action: HoneypotAction,
        val roleId: Long?,
        val timeoutMinutes: Long?,
        val reason: String?,
        // Added: carries the enabled state so callers no longer need the entity.
        val enabled: Boolean = true,
        // Added: members with one of these roles may write in the channel without being punished.
        val exemptRoleIds: Set<Long> = emptySet()
    )

    /** Reasons why a configuration must not be saved; [key] is the localization key of the message. */
    enum class ValidationError(val key: String) {
        ACTION_NOT_ALLOWED("honeypot.invalid_action"),
        ROLE_REQUIRED("honeypot.role_required"),
        ROLE_NOT_ALLOWED("honeypot.role_only_for_role_actions"),
        TIMEOUT_REQUIRED("honeypot.timeout_required"),
        TIMEOUT_OUT_OF_RANGE("honeypot.timeout_too_long"),
        TIMEOUT_NOT_ALLOWED("honeypot.timeout_only_for_timeout"),
        MESSAGE_TOO_LONG("honeypot.message_too_long"),
        REASON_TOO_LONG("honeypot.reason_too_long")
    }

    /** Immutable cache content together with the invalidation version it was loaded for. */
    private class Snapshot(
        val configs: Map<Long, ConfigDto>,
        val version: Long,
        val loadedAt: TimeSource.Monotonic.ValueTimeMark
    )

    // Added: in-memory cache of active honeypots, replaces one DB query per message.
    // The TTL makes feature bits or rows changed directly in the database take effect.
    internal var cacheTtl = 60.seconds
    private val cacheVersion = AtomicLong()
    private val reloadMutex = Mutex()

    @Volatile
    private var snapshot: Snapshot? = null

    /**
     * Returns the active honeypot of a channel, or null. A honeypot is active if it is
     * enabled and its guild has [GuildFeature.HONEYPOT]. Negative lookups are a map miss.
     */
    suspend fun findActive(guildId: Long, channelId: Long): ConfigDto? =
        activeConfigs()[channelId]?.takeIf { it.guildId == guildId }

    private fun Snapshot.isFresh() = version == cacheVersion.get() && loadedAt.elapsedNow() < cacheTtl

    private suspend fun activeConfigs(): Map<Long, ConfigDto> {
        snapshot?.let { if (it.isFresh()) return it.configs }

        return reloadMutex.withLock {
            snapshot?.let { if (it.isFresh()) return@withLock it.configs }

            // Read the version before querying: a change during the load marks the result stale.
            val version = cacheVersion.get()
            val configs = loadActiveConfigs()
            snapshot = Snapshot(configs, version, TimeSource.Monotonic.markNow())
            configs
        }
    }

    private suspend fun loadActiveConfigs(): Map<Long, ConfigDto> = dbContext.doTransaction {
        val enabled = HoneypotConfigEntity.find { HoneypotConfigs.enabled eq true }.map { it.toDto() }
        val featureGuilds = Guild.find { Guilds.id inList enabled.map { it.guildId }.distinct() }
            .filter { it.guildFeatures?.contains(GuildFeature.HONEYPOT) == true }
            .mapTo(hashSetOf()) { it.id.value }

        enabled.filter { it.guildId in featureGuilds }.associateBy { it.channelId }
    }

    // Changed: also called by /features, so that turning the feature on or off takes effect at once.
    fun invalidate() {
        cacheVersion.incrementAndGet()
    }

    private fun findRow(guildId: Long, channelId: Long): HoneypotConfigEntity? =
        HoneypotConfigEntity.find {
            (HoneypotConfigs.guildId eq guildId) and (HoneypotConfigs.channelId eq channelId)
        }.firstOrNull()

    private fun HoneypotConfigEntity.toDto() = ConfigDto(
        guildId = guildId,
        channelId = channelId,
        content = content,
        imageUrl = imageUrl,
        action = ordinalToAction(actionType),
        roleId = roleId,
        timeoutMinutes = timeoutMinutes,
        reason = reason,
        enabled = enabled,
        // Added: the column stores the ids comma-separated.
        exemptRoleIds = exemptRoleIds.orEmpty().split(',').mapNotNullTo(linkedSetOf()) { it.toLongOrNull() }
    )

    private fun HoneypotConfigEntity.apply(dto: ConfigDto) {
        content = dto.content
        imageUrl = dto.imageUrl
        actionType = dto.action.ordinal
        roleId = dto.roleId
        timeoutMinutes = dto.timeoutMinutes
        reason = dto.reason
        // Added: an empty selection is stored as null.
        exemptRoleIds = dto.exemptRoleIds.takeIf { it.isNotEmpty() }?.joinToString(",")
        // Added: updatedAt is mandatory and was never set.
        updatedAt = Instant.now().toEpochMilli()
    }

    /**
     * Creates the configuration of a channel or overwrites it, and (re-)enables it.
     * Returns false, without changing anything, if the channel's row belongs to another guild.
     */
    suspend fun upsertConfig(dto: ConfigDto): Boolean {
        val saved = dbContext.doTransaction {
            val existing = HoneypotConfigEntity.find { HoneypotConfigs.channelId eq dto.channelId }
                .firstOrNull()

            when {
                // Changed: a foreign row used to be silently moved to the caller's guild.
                existing != null && existing.guildId != dto.guildId -> false
                existing != null -> {
                    existing.enabled = true
                    existing.apply(dto)
                    true
                }
                else -> {
                    HoneypotConfigEntity.new {
                        guildId = dto.guildId
                        channelId = dto.channelId
                        enabled = true
                        // Added: createdAt is mandatory without default, inserts failed without it.
                        createdAt = Instant.now().toEpochMilli()
                        apply(dto)
                    }
                    true
                }
            }
        }
        invalidate()
        return saved
    }

    /**
     * Updates an existing configuration of [ConfigDto.guildId] and keeps its enabled state.
     * Returns false if that guild has no configuration for the channel.
     */
    suspend fun updateConfig(dto: ConfigDto): Boolean {
        val updated = dbContext.doTransaction {
            val row = findRow(dto.guildId, dto.channelId) ?: return@doTransaction false
            row.apply(dto)
            true
        }
        invalidate()
        return updated
    }

    /** Returns the configuration of a channel within a guild, enabled or not. */
    suspend fun getConfig(guildId: Long, channelId: Long): ConfigDto? = dbContext.doTransaction {
        findRow(guildId, channelId)?.toDto()
    }

    /**
     * Enables or disables honeypot monitoring for a channel of [guildId].
     * Returns true if a config row of that guild existed and was updated.
     */
    suspend fun setEnabled(guildId: Long, channelId: Long, enabled: Boolean): Boolean {
        val changed = dbContext.doTransaction {
            // Changed: the lookup ignored guildId, so foreign honeypots could be disabled.
            val row = findRow(guildId, channelId) ?: return@doTransaction false
            row.enabled = enabled
            row.updatedAt = Instant.now().toEpochMilli()
            true
        }
        invalidate()
        return changed
    }

    /**
     * Deletes the honeypot config of a channel of [guildId], stopping monitoring.
     * Returns false if that guild has no configuration for the channel.
     */
    suspend fun deleteConfig(guildId: Long, channelId: Long): Boolean {
        val deleted = dbContext.doTransaction {
            // Changed: the lookup ignored guildId, so foreign honeypots could be deleted.
            val row = findRow(guildId, channelId) ?: return@doTransaction false
            row.delete()
            true
        }
        invalidate()
        return deleted
    }

    /** Returns all honeypot configs for a guild. */
    suspend fun listByGuild(guildId: Long): List<ConfigDto> = dbContext.doTransaction {
        // Changed: returns detached DTOs instead of entities.
        HoneypotConfigEntity.find { HoneypotConfigs.guildId eq guildId }.map { it.toDto() }
    }

    fun ordinalToAction(ordinal: Int): HoneypotAction = HoneypotAction.entries
        .getOrNull(ordinal) ?: HoneypotAction.LOG_ONLY

    companion object {
        /** Discord's maximum timeout: 28 days. */
        const val MAX_TIMEOUT_MINUTES = 40320L

        /** Discord's maximum message length. */
        const val MAX_MESSAGE_LENGTH = 2000

        /** Size of the hpc_reason column and of Discord's audit-log reason. */
        const val MAX_REASON_LENGTH = 512

        /** Actions which assign the configured role. */
        val ROLE_ACTIONS = setOf(HoneypotAction.ROLE_ASSIGN, HoneypotAction.SPY_ROLE, HoneypotAction.UNDERCOVER_ROLE)

        /** The message posted into the honeypot channel: the content followed by the optional image URL. */
        fun messageText(content: String, imageUrl: String?): String =
            if (imageUrl.isNullOrBlank()) content else "$content\n$imageUrl"

        /** Checks the options which are already known before the modal is opened. */
        fun validateOptions(action: HoneypotAction, roleId: Long?, timeoutMinutes: Long?): ValidationError? = when {
            // UNBAN is meaningless for a honeypot: whoever writes is not banned.
            action == HoneypotAction.UNBAN -> ValidationError.ACTION_NOT_ALLOWED
            action in ROLE_ACTIONS && roleId == null -> ValidationError.ROLE_REQUIRED
            action !in ROLE_ACTIONS && roleId != null -> ValidationError.ROLE_NOT_ALLOWED
            action == HoneypotAction.TIMEOUT && timeoutMinutes == null -> ValidationError.TIMEOUT_REQUIRED
            action != HoneypotAction.TIMEOUT && timeoutMinutes != null -> ValidationError.TIMEOUT_NOT_ALLOWED
            timeoutMinutes != null && timeoutMinutes !in 1..MAX_TIMEOUT_MINUTES -> ValidationError.TIMEOUT_OUT_OF_RANGE
            else -> null
        }

        /** Checks a complete configuration before it is saved. */
        fun validate(dto: ConfigDto): ValidationError? =
            validateOptions(dto.action, dto.roleId, dto.timeoutMinutes) ?: when {
                messageText(dto.content, dto.imageUrl).length > MAX_MESSAGE_LENGTH -> ValidationError.MESSAGE_TOO_LONG
                (dto.reason?.length ?: 0) > MAX_REASON_LENGTH -> ValidationError.REASON_TOO_LONG
                else -> null
            }
    }
}
