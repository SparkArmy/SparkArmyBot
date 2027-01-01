package de.sparkarmy.service.punishment

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.database.entity.PunishmentConfigEntity
import de.sparkarmy.database.table.ModerationLogs
import de.sparkarmy.model.honeypot.LogSource
import de.sparkarmy.model.honeypot.ModerationAction
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import java.net.URI
import java.time.Instant

/**
 * Added: stores punishments and the settings of /punishment. Does not talk to Discord,
 * see [PunishmentExecutor].
 *
 * A punishment is in force until it expires, is lifted by hand (both `endedAt`) or is
 * forgiven (`revertedAt`).
 */
@BService
class PunishmentService(private val dbContext: DBContext) {

    data class Config(
        val warnRoleId: Long? = null,
        val muteRoleId: Long? = null,
        val appealChannelId: Long? = null,
        /** For users who were removed from the server, whose button clicks do not reach the bot. */
        val appealLink: String? = null
    )

    data class NewPunishment(
        val guildId: Long,
        val targetUserId: Long,
        /** Null if the bot acts on its own. */
        val moderatorId: Long?,
        val action: ModerationAction,
        val reason: String,
        val durationMinutes: Long? = null,
        val roleId: Long? = null,
        val channelId: Long? = null
    )

    suspend fun getConfig(guildId: Long): Config = dbContext.doTransaction {
        PunishmentConfigEntity.findById(guildId)
            ?.let { Config(it.warnRoleId, it.muteRoleId, it.appealChannelId, it.appealLink) }
            ?: Config()
    }

    suspend fun saveConfig(guildId: Long, config: Config) = dbContext.doTransaction {
        val row = PunishmentConfigEntity.findById(guildId) ?: PunishmentConfigEntity.new(guildId) {}
        row.warnRoleId = config.warnRoleId
        row.muteRoleId = config.muteRoleId
        row.appealChannelId = config.appealChannelId
        row.appealLink = config.appealLink
    }

    suspend fun create(punishment: NewPunishment): ModerationLogEntity = dbContext.doTransaction {
        val now = Instant.now().toEpochMilli()
        ModerationLogEntity.new {
            guildId = punishment.guildId
            targetUserId = punishment.targetUserId
            executorUserId = punishment.moderatorId
            logSource = LogSource.COMMAND.ordinal
            logActionType = punishment.action.ordinal
            roleId = punishment.roleId
            reason = punishment.reason
            durationMinutes = punishment.durationMinutes
            channelId = punishment.channelId
            executedAt = now
            expiresAt = punishment.durationMinutes?.let { now + it * MILLIS_PER_MINUTE }
        }.also { it.flush() }
    }

    suspend fun find(id: Long, guildId: Long): ModerationLogEntity? = dbContext.doTransaction {
        ModerationLogEntity.findById(id)?.takeIf { it.guildId == guildId }
    }

    /**
     * Entries of a user which /punishment forgive may take back. With [action] that is the newest
     * one of this type, preferring one in force. Without it, the newest one in force of each type,
     * so the caller has to ask for the type if there are several.
     */
    suspend fun findForgivable(guildId: Long, userId: Long, action: ModerationAction?): List<ModerationLogEntity> =
        dbContext.doTransaction {
            val rows = ModerationLogEntity.find {
                (ModerationLogs.guildId eq guildId) and
                    (ModerationLogs.targetUserId eq userId) and
                    ModerationLogs.revertedAt.isNull()
            }.sortedByDescending { it.id.value }

            if (action == null) {
                rows.filter { isUnfinished(it) }.distinctBy { it.logActionType }
            } else {
                val ofType = rows.filter { it.logActionType == action.ordinal }
                listOfNotNull(ofType.firstOrNull { isUnfinished(it) } ?: ofType.firstOrNull())
            }
        }

    /** For appeals by DM, where the guild is not known. The caller has to check the target. */
    suspend fun findForAppeal(id: Long): ModerationLogEntity? = dbContext.doTransaction {
        ModerationLogEntity.findById(id)
    }

    suspend fun delete(id: Long) = dbContext.doTransaction {
        ModerationLogEntity.findById(id)?.delete()
    }

    suspend fun markEnded(id: Long) = dbContext.doTransaction {
        ModerationLogEntity.findById(id)?.let { it.endedAt = Instant.now().toEpochMilli() }
    }

    /**
     * Ends all punishments of [actions] still in force, because they were lifted by hand or
     * replaced by the one with [exceptId]. With [roleId], only those which assigned that role.
     */
    suspend fun endActive(
        guildId: Long,
        userId: Long,
        actions: Set<ModerationAction>,
        exceptId: Long? = null,
        roleId: Long? = null
    ) = dbContext.doTransaction {
        val now = Instant.now().toEpochMilli()
        openRows(guildId, userId, actions)
            .filter { it.id.value != exceptId && (roleId == null || it.roleId == roleId) }
            .forEach { it.endedAt = now }
    }

    /** Punishments of [actions] which are in force for a user. */
    suspend fun findActive(
        guildId: Long,
        userId: Long,
        actions: Set<ModerationAction>
    ): List<ModerationLogEntity> = dbContext.doTransaction {
        openRows(guildId, userId, actions).filter { isActive(it) }
    }

    private fun openRows(guildId: Long, userId: Long, actions: Set<ModerationAction>): List<ModerationLogEntity> =
        ModerationLogEntity.find {
            (ModerationLogs.guildId eq guildId) and
                (ModerationLogs.targetUserId eq userId) and
                (ModerationLogs.logActionType inList actions.map { it.ordinal }) and
                ModerationLogs.endedAt.isNull() and
                ModerationLogs.revertedAt.isNull()
        }.toList()

    /** Temporary punishments whose time is up but which were not ended yet. */
    suspend fun findDue(): List<ModerationLogEntity> = dbContext.doTransaction {
        ModerationLogEntity.find {
            (ModerationLogs.expiresAt lessEq Instant.now().toEpochMilli()) and
                ModerationLogs.endedAt.isNull() and
                ModerationLogs.revertedAt.isNull()
        }.toList()
    }

    /** Returns false if the user already appealed against this punishment. */
    suspend fun markAppealed(id: Long): Boolean = dbContext.doTransaction {
        val row = ModerationLogEntity.findById(id)
        if (row == null || row.appealedAt != null) return@doTransaction false
        row.appealedAt = Instant.now().toEpochMilli()
        true
    }

    /** Allows another attempt if the appeal could not be delivered. */
    suspend fun clearAppealed(id: Long) = dbContext.doTransaction {
        ModerationLogEntity.findById(id)?.let { it.appealedAt = null }
    }

    companion object {
        /** Limit of Discord's link buttons. */
        const val MAX_LINK_LENGTH = 512

        /** Only https links with a host, as Discord rejects a DM with an invalid button. */
        fun isValidLink(text: String): Boolean = text.length <= MAX_LINK_LENGTH &&
            runCatching { URI(text) }.getOrNull()?.let { it.scheme == "https" && !it.host.isNullOrEmpty() } == true

        private val USER_ID = Regex("(?:<@!?)?(\\d{17,20})>?")

        /** Parses a user id or a mention, or returns null. */
        fun parseUserId(text: String): Long? = USER_ID.matchEntire(text.trim())?.groupValues?.get(1)?.toLongOrNull()

        private const val MILLIS_PER_MINUTE = 60_000L

        val BANS = setOf(ModerationAction.BAN, ModerationAction.TEMPBAN)
        val MUTES = setOf(ModerationAction.MUTE)
        val TIMEOUTS = setOf(ModerationAction.TIMEOUT)
        // Changed: no longer private, the audit log ends warnings as well.
        val WARNS = setOf(ModerationAction.WARN)

        /** Actions which stay in force for some time, unlike e.g. a kick. */
        private val LASTING = BANS + MUTES + TIMEOUTS + WARNS

        /** Actions which a new punishment with [action] replaces. Warnings add up instead. */
        fun replacedBy(action: ModerationAction): Set<ModerationAction> =
            listOf(BANS, MUTES, TIMEOUTS).firstOrNull { action in it }.orEmpty()

        /** True while [row] is in force, or its time is up but it still has to be lifted by the job. */
        fun isUnfinished(row: ModerationLogEntity): Boolean =
            isActive(row) || (row.expiresAt != null && row.endedAt == null && row.revertedAt == null)

        fun isActive(row: ModerationLogEntity, now: Long = Instant.now().toEpochMilli()): Boolean {
            if (row.endedAt != null || row.revertedAt != null) return false
            if (LASTING.none { it.ordinal == row.logActionType }) return false
            // Entries of the catch zone and the audit log only have a duration.
            val expiresAt = row.expiresAt ?: row.durationMinutes?.let { row.executedAt + it * MILLIS_PER_MINUTE }
            return expiresAt == null || expiresAt > now
        }
    }
}
