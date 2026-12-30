package de.sparkarmy.service.gdpr

import de.sparkarmy.database.entity.ArchivedChannelEntity
import de.sparkarmy.database.entity.FeedbackEntity
import de.sparkarmy.database.entity.FeedbackVoteEntity
import de.sparkarmy.database.table.ArchivedChannels
import de.sparkarmy.database.table.FeedbackVotes
import de.sparkarmy.database.table.Feedbacks
import de.sparkarmy.service.archive.ArchiveService
import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.database.entity.DataDeletionRequestEntity
import de.sparkarmy.database.entity.ModerationLogEntity
import de.sparkarmy.database.entity.TicketEntity
import de.sparkarmy.database.entity.User
import de.sparkarmy.database.table.DataDeletionRequests
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.database.table.Members
import de.sparkarmy.database.table.Tickets
import de.sparkarmy.database.table.Users
import de.sparkarmy.database.table.ModerationLogs
import de.sparkarmy.model.DeletedUser
import de.sparkarmy.model.honeypot.DeletionStatus
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.service.punishment.PunishmentService
import io.github.freya022.botcommands.api.core.service.annotations.BService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import java.time.Instant

@BService
class GdprService(
    private val dbContext: DBContext,
    // Added: holds recent messages for the message log.
    private val messageCache: MessageCache,
    // Added: holds names and avatars of users.
    private val userCacheView: UserCacheView
) {

    /** Outcome of an admin decision on a request. Added so commands no longer report success blindly. */
    enum class ProcessResult {
        SUCCESS,
        /** No request with that id exists in the admin's guild. */
        NOT_FOUND,
        /** The request's status does not allow this decision. */
        INVALID_STATE,
        /** Added: the data can only be erased once all punishments of the user are over. */
        PUNISHMENT_IN_FORCE
    }

    /** @property isNew false if the user already had an open request, which [id] then belongs to */
    data class Submitted(val id: Long, val isNew: Boolean)

    private val submitting = Mutex()

    /** Added: creates a request, unless the user still has an open one in this guild. */
    suspend fun submitRequest(userId: Long, guildId: Long, reason: String?): Submitted =
        // One after the other, so sending the command twice at once does not create two.
        submitting.withLock {
            val open = dbContext.doTransaction {
                DataDeletionRequestEntity.find {
                    (DataDeletionRequests.userId eq userId) and (DataDeletionRequests.guildId eq guildId) and
                        (DataDeletionRequests.deletionStatus eq DeletionStatus.PENDING.ordinal)
                }.firstOrNull()?.id?.value
            }
            if (open != null) Submitted(open, isNew = false)
            else Submitted(createRequest(userId, guildId, reason), isNew = true)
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

    /** Added: remembers the log message of a request, to remove its buttons once it is closed. */
    suspend fun setLogMessage(requestId: Long, channelId: Long, messageId: Long) = dbContext.doTransaction {
        DataDeletionRequestEntity.findById(requestId)?.let {
            it.logChannelId = channelId
            it.logMessageId = messageId
        }
    }

    private fun findInGuild(requestId: Long, guildId: Long): DataDeletionRequestEntity? =
        DataDeletionRequestEntity.findById(requestId)?.takeIf { it.guildId == guildId }

    /**
     * Decides a PENDING request of [guildId] and thereby finishes it. Approval erases the user's data.
     *
     * Changed: approval leads straight to COMPLETED instead of APPROVED, as nothing is left to do
     * afterwards. The separate completeRequest and the helper shared with it are gone.
     */
    suspend fun processRequest(
        requestId: Long,
        guildId: Long,
        approved: Boolean,
        processedBy: Long?
    ): ProcessResult = dbContext.doTransaction {
        // The guild is checked, otherwise any admin could erase data for requests of other servers.
        val request = findInGuild(requestId, guildId) ?: return@doTransaction ProcessResult.NOT_FOUND
        // Only pending requests can be decided, e.g. erased data cannot be "rejected" afterwards.
        if (request.deletionStatus != DeletionStatus.PENDING.ordinal) return@doTransaction ProcessResult.INVALID_STATE

        // Added: without the user's id, a temporary ban would never end, and leaving and rejoining
        // would be enough to get rid of a mute. The request stays open until then.
        if (approved && hasPunishmentInForce(request.userId, guildId)) {
            return@doTransaction ProcessResult.PUNISHMENT_IN_FORCE
        }

        // Added: ddr_processed_by references table_user, the admin may not have a row yet.
        // Flushed right away so it exists before the request is updated.
        if (processedBy != null && User.findById(processedBy) == null) {
            User.new(processedBy) { username = "Unknown User" }.flush()
        }

        request.deletionStatus = (if (approved) DeletionStatus.COMPLETED else DeletionStatus.REJECTED).ordinal
        request.processedBy = processedBy
        request.processedAt = Instant.now().toEpochMilli()

        if (approved) {
            eraseUserData(request.userId, request.guildId)
        }
        ProcessResult.SUCCESS
    }

    /** Added: also true for expired punishments which the background job did not lift yet. */
    private fun hasPunishmentInForce(userId: Long, guildId: Long): Boolean = ModerationLogEntity.find {
        (ModerationLogs.targetUserId eq userId) and (ModerationLogs.guildId eq guildId)
    }.any { PunishmentService.isUnfinished(it) }

    /**
     * Erases/anonymizes personal data for a user. Idempotent: safe to run multiple times.
     * A null [guildId] erases across all guilds.
     *
     * - table_user: username -> "[GELÖSCHT]", displayname/avatar/banner -> null (always global)
     * - table_member: rows for the user deleted (guild-scoped when guildId is provided)
     * - table_moderation_log (guild-scoped when guildId is provided): reason and revert reason ->
     *   "[GELÖSCHT DSGVO]" where the user is the target; target/executor/reverted-by -> [DeletedUser]
     *   where it is the user. The caller has to check that no punishment is in force any more
     * - table_ticket (guild-scoped when guildId is provided): opener, handler and closer -> null where
     *   it is the user; close reason -> null where the user is the opener
     * - user cache: entry of the user forgotten (always global)
     * - message cache: messages of the user forgotten (guild-scoped when guildId is provided)
     * - table_data_deletion_request: retained as audit proof
     */
    suspend fun eraseUserData(userId: Long, guildId: Long?) = dbContext.doTransaction {
        // Added: in memory only, so it does not depend on the transaction.
        messageCache.removeUser(userId, guildId)
        // Added: otherwise the old name would stay available until the entry expires.
        userCacheView.remove(userId)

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
            if (it.targetUserId == userId) {
                // Added: the id stayed and was shown by /moderation-log list.
                it.targetUserId = DeletedUser.ID
                it.reason = "[GELÖSCHT DSGVO]"
                // Added: free text since /punishment forgive, before it was always the same.
                if (it.revertReason != null) it.revertReason = "[GELÖSCHT DSGVO]"
            }
            // Changed: were null, which also stands for actions of the bot itself.
            if (it.executorUserId == userId) it.executorUserId = DeletedUser.ID
            if (it.revertedBy == userId) it.revertedBy = DeletedUser.ID
        }

        // Added: tickets stay for the statistics of the team, without anything about the user.
        TicketEntity.find {
            val concernsUser = (Tickets.openerId eq userId) or
                (Tickets.handlerId eq userId) or
                (Tickets.closedBy eq userId)
            if (guildId == null) concernsUser else concernsUser and (Tickets.guildId eq guildId)
        }.forEach {
            if (it.openerId == userId) {
                it.openerId = null
                it.closeReason = null
            }
            if (it.handlerId == userId) it.handlerId = null
            if (it.closedBy == userId) it.closedBy = null
        }

        // Added: the text is removed as well, FeedbackManager.cleanErased then changes the messages.
        FeedbackEntity.find {
            val ofUser = Feedbacks.authorId eq userId
            if (guildId == null) ofUser else ofUser and (Feedbacks.guildId eq guildId)
        }.forEach {
            it.authorId = null
            it.title = ""
            it.text = ""
            // May refer to the text or the author.
            it.comment = null
        }
        FeedbackVoteEntity.find { FeedbackVotes.userId eq userId }.forEach { vote ->
            if (guildId == null || FeedbackEntity.findById(vote.feedbackId)?.guildId == guildId) vote.delete()
        }

        // Added: archived channels remember permissions, which can belong to single members.
        val archived = if (guildId == null) ArchivedChannelEntity.all()
        else ArchivedChannelEntity.find { ArchivedChannels.guildId eq guildId }
        archived.forEach { row ->
            val overrides = ArchiveService.read(row.overrides)
            if (overrides.any { it.id == userId }) {
                row.overrides = ArchiveService.write(overrides.filter { it.id != userId })
            }
        }
    }
}
