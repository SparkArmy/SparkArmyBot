package de.sparkarmy.service.feedback

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.FeedbackChannelEntity
import de.sparkarmy.database.entity.FeedbackEntity
import de.sparkarmy.database.entity.FeedbackVoteEntity
import de.sparkarmy.database.table.FeedbackChannels
import de.sparkarmy.database.table.FeedbackVotes
import de.sparkarmy.database.table.Feedbacks
import de.sparkarmy.model.feedback.FeedbackCategory
import de.sparkarmy.model.feedback.FeedbackStatus
import io.github.freya022.botcommands.api.core.service.annotations.BService
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greater
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import java.time.Duration
import java.time.Instant

/** Added: stores feedback, votes and where feedback is posted. */
@BService
class FeedbackService(private val dbContext: DBContext) {

    /** Where feedback of [category] is posted. [teamRoleId] may set its status, besides admins. */
    data class Target(val guildId: Long, val category: FeedbackCategory, val channelId: Long, val teamRoleId: Long?)

    data class Feedback(
        val id: Long,
        val guildId: Long,
        val category: FeedbackCategory,
        val channelId: Long?,
        val messageId: Long?,
        /** Null after the author asked for erasure. */
        val authorId: Long?,
        val title: String,
        val text: String,
        val status: FeedbackStatus,
        val comment: String?,
        val votesFor: Int,
        val votesAgainst: Int
    )

    // Clicking twice at once would otherwise violate the unique constraint.
    private val voteMutex = Mutex()

    suspend fun setTarget(target: Target) = dbContext.doTransaction {
        val row = targetRow(target.guildId, target.category)
        if (row != null) {
            row.channelId = target.channelId
            row.teamRoleId = target.teamRoleId
        } else {
            FeedbackChannelEntity.new {
                guildId = target.guildId
                category = target.category.ordinal
                channelId = target.channelId
                teamRoleId = target.teamRoleId
            }
        }
    }

    /** Returns false if there was none. */
    suspend fun removeTarget(guildId: Long, category: FeedbackCategory): Boolean = dbContext.doTransaction {
        targetRow(guildId, category)?.delete() != null
    }

    suspend fun findTarget(guildId: Long, category: FeedbackCategory): Target? = dbContext.doTransaction {
        targetRow(guildId, category)?.toDto()
    }

    suspend fun targets(guildId: Long): List<Target> = dbContext.doTransaction {
        FeedbackChannelEntity.find { FeedbackChannels.guildId eq guildId }.map { it.toDto() }.sortedBy { it.category }
    }

    private fun targetRow(guildId: Long, category: FeedbackCategory) = FeedbackChannelEntity.find {
        (FeedbackChannels.guildId eq guildId) and (FeedbackChannels.category eq category.ordinal)
    }.firstOrNull()

    /** Whether [userId] has to wait before giving feedback again. */
    suspend fun isOnCooldown(guildId: Long, userId: Long): Boolean = dbContext.doTransaction {
        val since = Instant.now().minus(COOLDOWN).toEpochMilli()
        !FeedbackEntity.find {
            (Feedbacks.guildId eq guildId) and (Feedbacks.authorId eq userId) and (Feedbacks.createdAt greater since)
        }.empty()
    }

    suspend fun create(guildId: Long, category: FeedbackCategory, authorId: Long, title: String, text: String): Feedback =
        dbContext.doTransaction {
            FeedbackEntity.new {
                this.guildId = guildId
                this.category = category.ordinal
                this.authorId = authorId
                this.title = title
                this.text = text
                status = FeedbackStatus.OPEN.ordinal
                createdAt = Instant.now().toEpochMilli()
            }.also { it.flush() }.toDto()
        }

    suspend fun setMessage(id: Long, channelId: Long, messageId: Long) = dbContext.doTransaction {
        FeedbackEntity.findById(id)?.let {
            it.channelId = channelId
            it.messageId = messageId
        }
    }

    suspend fun delete(id: Long) = dbContext.doTransaction { FeedbackEntity.findById(id)?.delete() }

    suspend fun find(id: Long, guildId: Long): Feedback? = dbContext.doTransaction {
        FeedbackEntity.findById(id)?.takeIf { it.guildId == guildId }?.toDto()
    }

    /** Voting the same again takes the vote back. Returns false if the feedback cannot be voted on (any more). */
    suspend fun vote(id: Long, userId: Long, inFavor: Boolean): Boolean = voteMutex.withLock {
        dbContext.doTransaction {
            val feedback = FeedbackEntity.findById(id) ?: return@doTransaction false
            if (!FeedbackStatus.entries[feedback.status].undecided) return@doTransaction false
            val vote = FeedbackVoteEntity.find {
                (FeedbackVotes.feedbackId eq id) and (FeedbackVotes.userId eq userId)
            }.firstOrNull()
            when {
                vote == null -> FeedbackVoteEntity.new {
                    feedbackId = id
                    this.userId = userId
                    this.inFavor = inFavor
                }
                vote.inFavor == inFavor -> vote.delete()
                else -> vote.inFavor = inFavor
            }
            true
        }
    }

    /** Votes are kept. */
    suspend fun setStatus(id: Long, status: FeedbackStatus, comment: String?) = dbContext.doTransaction {
        FeedbackEntity.findById(id)?.let {
            it.status = status.ordinal
            it.comment = comment
        }
    }

    /** Feedback erased from the database whose message still has to be cleaned. */
    suspend fun findErased(guildId: Long): List<Feedback> = dbContext.doTransaction {
        FeedbackEntity.find {
            (Feedbacks.guildId eq guildId) and Feedbacks.authorId.isNull() and Feedbacks.messageId.isNotNull()
        }.map { it.toDto() }
    }

    suspend fun clearMessage(id: Long) = dbContext.doTransaction { FeedbackEntity.findById(id)?.messageId = null }

    private fun FeedbackChannelEntity.toDto() = Target(guildId, FeedbackCategory.entries[category], channelId, teamRoleId)

    private fun FeedbackEntity.toDto(): Feedback {
        val votes = FeedbackVoteEntity.find { FeedbackVotes.feedbackId eq id.value }.map { it.inFavor }
        return Feedback(
            id = id.value,
            guildId = guildId,
            category = FeedbackCategory.entries[category],
            channelId = channelId,
            messageId = messageId,
            authorId = authorId,
            title = title,
            text = text,
            status = FeedbackStatus.entries[status],
            comment = comment,
            votesFor = votes.count { it },
            votesAgainst = votes.count { !it }
        )
    }

    companion object {
        const val MAX_TITLE_LENGTH = 100
        const val MAX_TEXT_LENGTH = 2000
        const val MAX_COMMENT_LENGTH = 500
        private val COOLDOWN = Duration.ofMinutes(1)
    }
}
