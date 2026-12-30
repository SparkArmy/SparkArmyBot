package de.sparkarmy.database.entity

import de.sparkarmy.database.table.FeedbackChannels
import de.sparkarmy.database.table.FeedbackVotes
import de.sparkarmy.database.table.Feedbacks
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: where feedback of one category is posted. */
class FeedbackChannelEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<FeedbackChannelEntity>(FeedbackChannels)

    var guildId by FeedbackChannels.guildId
    var category by FeedbackChannels.category
    var channelId by FeedbackChannels.channelId
    var teamRoleId by FeedbackChannels.teamRoleId
}

/** Added: feedback of a member. */
class FeedbackEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<FeedbackEntity>(Feedbacks)

    var guildId by Feedbacks.guildId
    var category by Feedbacks.category
    var channelId by Feedbacks.channelId
    var messageId by Feedbacks.messageId
    var authorId by Feedbacks.authorId
    var title by Feedbacks.title
    var text by Feedbacks.text
    var status by Feedbacks.status
    var comment by Feedbacks.comment
    var createdAt by Feedbacks.createdAt
}

/** Added: the vote of one member about feedback. */
class FeedbackVoteEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<FeedbackVoteEntity>(FeedbackVotes)

    var feedbackId by FeedbackVotes.feedbackId
    var userId by FeedbackVotes.userId
    var inFavor by FeedbackVotes.inFavor
}
