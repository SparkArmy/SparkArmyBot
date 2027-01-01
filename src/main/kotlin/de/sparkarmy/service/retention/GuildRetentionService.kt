package de.sparkarmy.service.retention

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.database.entity.DataDeletionRequestEntity
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.DataDeletionRequests
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.database.table.ReactionRoleContainers
import de.sparkarmy.model.DeletedUser
import de.sparkarmy.service.language.Texts
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Duration
import java.time.Instant

private val logger = KotlinLogging.logger {}

/**
 * Added: deletes everything stored about a server [PERIOD] after the bot left it (GDPR). The period
 * keeps the data if the bot was only removed by accident.
 */
@BService
class GuildRetentionService(
    private val dbContext: DBContext,
    private val guildCacheView: GuildCacheView,
    private val userCacheView: UserCacheView
) {

    internal var now: () -> Instant = Instant::now

    /** The time of the first call counts, so the period does not start again. */
    suspend fun markLeft(guildId: Long) = dbContext.doTransaction {
        val time = now().toEpochMilli()
        Guilds.update({ (Guilds.id eq guildId) and Guilds.leftAt.isNull() }) { it[leftAt] = time }
        Unit
    }

    suspend fun markPresent(guildId: Long) = dbContext.doTransaction {
        Guilds.update({ (Guilds.id eq guildId) and Guilds.leftAt.isNotNull() }) { it[leftAt] = null }
        Unit
    }

    /**
     * Catches up on servers which were joined or left while the bot was offline.
     *
     * @param present all servers the bot is in, also those which are unavailable right now
     * @param isResponsible false for servers of other shards, nothing is known about those
     */
    suspend fun reconcile(present: Set<Long>, isResponsible: (Long) -> Boolean) {
        val stored = dbContext.doTransaction { Guild.all().map { it.id.value to it.leftAt } }
        for ((id, leftAt) in stored) {
            if (!isResponsible(id)) continue
            if (id in present) {
                if (leftAt != null) markPresent(id)
            } else if (leftAt == null) {
                logger.info { "The bot is not in guild $id any more, its data is deleted in ${PERIOD.toDays()} days" }
                markLeft(id)
            }
        }
    }

    /** Deletes the servers whose period is over, unless [isPresent] says that the bot is back. */
    suspend fun deleteExpired(isPresent: (Long) -> Boolean) {
        val limit = now().minus(PERIOD).toEpochMilli()
        val expired = dbContext.doTransaction {
            Guild.find { Guilds.leftAt.isNotNull() }.filter { it.leftAt!! <= limit }.map { it.id.value }
        }
        for (id in expired) {
            try {
                if (isPresent(id)) {
                    markPresent(id)
                } else {
                    delete(id)
                    logger.info { "Deleted all data of guild $id, the bot left it more than ${PERIOD.toDays()} days ago" }
                }
            } catch (e: Exception) {
                // One server which cannot be deleted does not stop the others, it is tried again later.
                if (e is CancellationException) throw e
                logger.error(e) { "Failed to delete the data of guild $id" }
            }
        }
    }

    private suspend fun delete(guildId: Long) {
        val users = dbContext.doTransaction {
            // Before anything is deleted, as nothing would lead to them afterwards.
            val users = usersOf(guildId)
            // These two are not deleted together with the server. All others are, by their foreign keys.
            ReactionRoleContainers.deleteWhere { ReactionRoleContainers.guildId eq guildId }
            DataDeletionRequestEntity.find { DataDeletionRequests.guildId eq guildId }.forEach { it.delete() }
            Guild.findById(guildId)?.delete()
            users
        }
        // Otherwise the server could not be saved if the bot was added again shortly afterwards.
        guildCacheView.remove(guildId)
        // Added: its language is stored with the server.
        Texts.forget(guildId)

        // Own transactions, so the deletion above stays if these fail.
        for (part in users.chunked(MAX_USERS_PER_QUERY)) {
            dbContext.doTransaction { deleteUnused(part) }
            part.forEach { userCacheView.remove(it) }
        }
    }

    private fun usersOf(guildId: Long): List<Long> {
        val sql = USER_COLUMNS.joinToString(" union ") { it.usersOfGuild(guildId) }
        return TransactionManager.current().exec(sql) { rows ->
            generateSequence { if (rows.next()) rows.getLong(1) else null }.toList()
        }.orEmpty().filter { it != 0L && it != DeletedUser.ID }
    }

    /** Keeps users who still appear on another server. */
    private fun deleteUnused(userIds: List<Long>) {
        // Only numbers, therefore nothing can be injected.
        val unused = USER_COLUMNS.joinToString(" and ") {
            "not exists (select 1 from ${it.table} where ${it.table}.${it.column} = table_user.pk_usr_id)"
        }
        TransactionManager.current().exec(
            "delete from table_user where pk_usr_id in (${userIds.joinToString(",")}) and $unused"
        )
    }

    /** A column which refers to table_user. */
    private class UserColumn(val table: String, val column: String, private val guildColumn: String?) {
        fun usersOfGuild(guildId: Long) = if (guildColumn != null) {
            "select $column from $table where $guildColumn = $guildId and $column is not null"
        } else {
            // Votes only know their feedback.
            "select $column from $table join table_feedback on fbv_feedback_id = pk_fdb_id where fdb_guild_id = $guildId"
        }
    }

    companion object {
        val PERIOD: Duration = Duration.ofDays(30)

        private const val MAX_USERS_PER_QUERY = 500

        /** Has to contain every column which refers to table_user, see the test. */
        private val USER_COLUMNS = listOf(
            UserColumn("table_member", "pk_fk_mbr_user_id", "pk_fk_mbr_guild_id"),
            UserColumn("table_moderation_log", "ml_target_user_id", "ml_guild_id"),
            UserColumn("table_moderation_log", "ml_executor_user_id", "ml_guild_id"),
            UserColumn("table_moderation_log", "ml_reverted_by", "ml_guild_id"),
            UserColumn("table_data_deletion_request", "ddr_user_id", "ddr_guild_id"),
            UserColumn("table_data_deletion_request", "ddr_processed_by", "ddr_guild_id"),
            UserColumn("table_ticket", "tkt_opener_id", "tkt_guild_id"),
            UserColumn("table_ticket", "tkt_handler_id", "tkt_guild_id"),
            UserColumn("table_ticket", "tkt_closed_by", "tkt_guild_id"),
            UserColumn("table_feedback", "fdb_author_id", "fdb_guild_id"),
            UserColumn("table_feedback_vote", "fbv_user_id", null)
        )

        /** For the test, as `table.column`. */
        internal val userColumns get() = USER_COLUMNS.map { "${it.table}.${it.column}" }.toSet()
    }
}
