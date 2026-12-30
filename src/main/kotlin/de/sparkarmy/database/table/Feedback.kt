package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** Table: table_feedback_channel. Added, see V0.7.0.0 for the columns. */
object FeedbackChannels : IdTable<Long>("table_feedback_channel") {
    override val id = long("pk_fbc_id").entityId().autoIncrement()

    val guildId = long("fbc_guild_id")
    val category = integer("fbc_category")
    val channelId = long("fbc_channel_id")
    val teamRoleId = long("fbc_team_role_id").nullable()
}

/** Table: table_feedback. Added, see V0.7.0.0 for the columns. */
object Feedbacks : IdTable<Long>("table_feedback") {
    override val id = long("pk_fdb_id").entityId().autoIncrement()

    val guildId = long("fdb_guild_id")
    val category = integer("fdb_category")
    val channelId = long("fdb_channel_id").nullable()
    val messageId = long("fdb_message_id").nullable()
    val authorId = long("fdb_author_id").nullable()
    val title = varchar("fdb_title", 100)
    val text = varchar("fdb_text", 2000)
    val status = integer("fdb_status")
    val comment = varchar("fdb_comment", 500).nullable()
    val createdAt = long("fdb_created_at")
}

/** Table: table_feedback_vote. Added, see V0.7.0.0 for the columns. */
object FeedbackVotes : IdTable<Long>("table_feedback_vote") {
    override val id = long("pk_fbv_id").entityId().autoIncrement()

    val feedbackId = long("fbv_feedback_id")
    val userId = long("fbv_user_id")
    val inFavor = bool("fbv_in_favor")
}
