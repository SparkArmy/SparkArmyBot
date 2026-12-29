package de.sparkarmy.service.gdpr

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.DataDeletionRequestEntity
import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.database.entity.User
import de.sparkarmy.database.table.DataDeletionRequests
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.database.table.Members
import de.sparkarmy.database.table.Users
import de.sparkarmy.database.table.ModerationLogs
import de.sparkarmy.model.honeypot.DeletionStatus
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import java.time.Instant

@BService
class GdprService(private val dbContext: DBContext) {

    /** Outcome of an admin decision on a request. Added so commands no longer report success blindly. */
    enum class ProcessResult {
        SUCCESS,
        /** No request with that id exists in the admin's guild. */
        NOT_FOUND,
        /** The request's status does not allow this decision. */
        INVALID_STATE
    }

    suspend fun createRequest(userId: Long, guildId: Long?, reason: String?): Long = dbContext.doTransaction {
        val request = DataDeletionRequestEntity.new {
            this.userId = userId
            this.guildId = guildId
            this.deletionStatus = DeletionStatus.PENDING.ordinal
            this.requestedAt = Instant.now().toEpochMilli()
            this.reason = reason
        }
        request.id.value
    }

    /**
     * Returns pending deletion requests for a guild (admin review queue), newest first.
     */
    suspend fun listPending(guildId: Long): List<DataDeletionRequestEntity> = dbContext.doTransaction {
        DataDeletionRequestEntity.find {
            (DataDeletionRequests.guildId eq guildId) and
                (DataDeletionRequests.deletionStatus eq DeletionStatus.PENDING.ordinal)
        }.toList()
            .sortedByDescending { it.requestedAt }
    }

    /**
     * Returns the latest deletion request for a user in a guild (or guild-wide if guildId is null).
     */
    suspend fun getLatestRequest(userId: Long, guildId: Long?): DataDeletionRequestEntity? = dbContext.doTransaction {
        DataDeletionRequestEntity.find { DataDeletionRequests.userId eq userId }
            .toList()
            .filter { guildId == null || it.guildId == guildId }
            .maxByOrNull { it.requestedAt }
    }

    /**
     * Returns a request of [guildId] by id, or null. Added for the outcome DM,
     * which queried the entity outside of a transaction and therefore never ran.
     */
    suspend fun getRequest(requestId: Long, guildId: Long): DataDeletionRequestEntity? = dbContext.doTransaction {
        findInGuild(requestId, guildId)
    }

    private fun findInGuild(requestId: Long, guildId: Long): DataDeletionRequestEntity? =
        DataDeletionRequestEntity.findById(requestId)?.takeIf { it.guildId == guildId }

    /**
     * Approves or rejects a PENDING request of [guildId]. Approval erases the user's data.
     */
    suspend fun processRequest(
        requestId: Long,
        guildId: Long,
        approved: Boolean,
        processedBy: Long?
    ): ProcessResult = decide(
        requestId,
        guildId,
        // Changed: only pending requests can be decided, e.g. erased data cannot be "rejected" afterwards.
        allowed = setOf(DeletionStatus.PENDING),
        newStatus = if (approved) DeletionStatus.APPROVED else DeletionStatus.REJECTED,
        processedBy = processedBy,
        erase = approved
    )

    /**
     * Marks a PENDING or APPROVED request of [guildId] as COMPLETED and erases/anonymizes the user's data.
     */
    suspend fun completeRequest(requestId: Long, guildId: Long, processedBy: Long?): ProcessResult = decide(
        requestId,
        guildId,
        allowed = setOf(DeletionStatus.PENDING, DeletionStatus.APPROVED),
        newStatus = DeletionStatus.COMPLETED,
        processedBy = processedBy,
        erase = true
    )

    // Added: shared by both decisions so the guild check cannot be forgotten.
    // Before, any admin could process (and thereby erase data for) requests of other servers by id.
    private suspend fun decide(
        requestId: Long,
        guildId: Long,
        allowed: Set<DeletionStatus>,
        newStatus: DeletionStatus,
        processedBy: Long?,
        erase: Boolean
    ): ProcessResult = dbContext.doTransaction {
        val request = findInGuild(requestId, guildId) ?: return@doTransaction ProcessResult.NOT_FOUND
        if (allowed.none { it.ordinal == request.deletionStatus }) return@doTransaction ProcessResult.INVALID_STATE

        // Added: ddr_processed_by references table_user, the admin may not have a row yet.
        // Flushed right away so it exists before the request is updated.
        if (processedBy != null && User.findById(processedBy) == null) {
            User.new(processedBy) { username = "Unknown User" }.flush()
        }

        request.deletionStatus = newStatus.ordinal
        request.processedBy = processedBy
        request.processedAt = Instant.now().toEpochMilli()

        if (erase) {
            eraseUserData(request.userId, request.guildId)
        }
        ProcessResult.SUCCESS
    }

    /**
     * Erases/anonymizes personal data for a user. Idempotent: safe to run multiple times.
     * A null [guildId] erases across all guilds.
     *
     * - table_user: username -> "[GELÖSCHT]", displayname/avatar/banner -> null (always global)
     * - table_member: rows for the user deleted (guild-scoped when guildId is provided)
     * - table_moderation_log (guild-scoped when guildId is provided): reason -> "[GELÖSCHT DSGVO]" where
     *   the user is the target; executor/reverted-by -> null where it is the user
     * - table_data_deletion_request: retained as audit proof
     */
    suspend fun eraseUserData(userId: Long, guildId: Long?) = dbContext.doTransaction {
        User.findById(userId)?.let {
            it.username = "[GELÖSCHT]"
            it.displayName = null
            it.avatar = null
            it.banner = null
        }

        // Changed: guildId was ignored, which deleted member rows of every server.
        val userEntityId = EntityID(userId, Users)
        Members.deleteWhere {
            val ofUser = Members.user eq userEntityId
            if (guildId == null) ofUser else ofUser and (Members.guild eq EntityID(guildId, Guilds))
        }

        // Changed: restricted to the guild, and also covers rows where the user was only the
        // executor or reverter. Their reason is about somebody else and is therefore kept.
        ModerationLogEntity.find {
            val concernsUser = (ModerationLogs.targetUserId eq userId) or
                (ModerationLogs.executorUserId eq userId) or
                (ModerationLogs.revertedBy eq userId)
            if (guildId == null) concernsUser else concernsUser and (ModerationLogs.guildId eq guildId)
        }.forEach {
            if (it.targetUserId == userId) it.reason = "[GELÖSCHT DSGVO]"
            if (it.executorUserId == userId) it.executorUserId = null
            if (it.revertedBy == userId) it.revertedBy = null
        }
    }
}
