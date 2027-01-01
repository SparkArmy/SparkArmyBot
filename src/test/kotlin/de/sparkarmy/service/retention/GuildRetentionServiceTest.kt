package de.sparkarmy.service.retention

import de.sparkarmy.config.Config
import de.sparkarmy.config.Discord
import de.sparkarmy.data.DBContext
import de.sparkarmy.data.DatabaseSource
import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.data.cache.UserCacheView
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.jdbc.Database
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.sql.DriverManager
import java.time.Duration
import java.time.Instant
import de.sparkarmy.config.Database as DbConfig
import net.dv8tion.jda.api.entities.Guild as JDAGuild

/**
 * Added: the data of servers the bot left. Runs all migrations instead of using the simplified tables
 * of the other tests, as most data is deleted by the foreign keys.
 */
class GuildRetentionServiceTest {

    private val url = "jdbc:h2:mem:retention_${System.nanoTime()};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
    private val connection = DriverManager.getConnection(url)

    init {
        File(javaClass.getResource("/db/migration")!!.toURI()).listFiles()!!
            // Changed: V0.11.1.0 only moves a sequence, with functions H2 does not know.
            .filterNot { it.name.startsWith("V0.3.2.0__") || it.name.startsWith("V0.11.1.0__") }
            .sortedWith(compareBy(versionOrder) { file -> file.name.drop(1).substringBefore("__").split(".").map { it.toInt() } })
            .forEach { sql(forH2(it.readText())) }
    }

    private val db = DBContext(
        DatabaseSource(
            Config(discord = Discord("", "", "", ""), database = DbConfig("", "", "", 0, "", "")),
            Database.connect(url, driver = "org.h2.Driver")
        )
    )
    private val guilds = GuildCacheView(db)
    private var time = Instant.parse("2026-12-30T12:00:00Z")
    private val service = GuildRetentionService(db, guilds, UserCacheView(db)).also { it.now = { time } }

    /**
     * H2 knows neither the type timestamptz nor how V0.3.2.0 turns it into numbers. The columns are
     * numbers right away instead, which leads to the same tables. It also accepts only one change per
     * "alter table", and no indexes for only some of the rows.
     */
    private fun forH2(migration: String) = migration
        .replace(Regex("timestamptz(.*)default now\\(\\)", RegexOption.IGNORE_CASE), "bigint$1default 0")
        .replace(Regex("timestamptz", RegexOption.IGNORE_CASE), "bigint")
        .replace(Regex("(create [^;]*index [^;]*\\))\\s+where [^;]*;", RegexOption.IGNORE_CASE), "$1;")
        .replace(Regex("(alter table\\s+\\S+)([^;]*);", RegexOption.IGNORE_CASE)) { match ->
            match.groupValues[2].split(Regex(",\\s*\\n(?=\\s*(add|drop|alter) )", RegexOption.IGNORE_CASE))
                .joinToString("\n") { "${match.groupValues[1]} $it;" }
        }

    private fun sql(text: String) = connection.createStatement().use { it.execute(text) }

    private fun longs(query: String): List<Long> = connection.createStatement().use { statement ->
        val rows = statement.executeQuery(query)
        generateSequence { if (rows.next()) rows.getLong(1) else null }.toList()
    }

    private fun guild(id: Long) = sql("insert into table_guild (pk_gld_id, gld_name, gld_owner_id) values ($id, 'Test', 1)")

    private fun guildIds() = longs("select pk_gld_id from table_guild order by 1")

    /** A row in every table with data of members, by [user]; user 9 is the moderator everywhere. */
    private fun fill(guild: Long, user: Long) {
        guild(guild)
        sql("insert into table_user (pk_usr_id, usr_username) values ($user, 'user') on conflict do nothing")
        sql("insert into table_user (pk_usr_id, usr_username) values (9, 'mod') on conflict do nothing")
        sql("insert into table_member (pk_fk_mbr_user_id, pk_fk_mbr_guild_id) values ($user, $guild)")
        sql("insert into table_moderation_log (ml_guild_id, ml_target_user_id, ml_executor_user_id, ml_action_type, ml_executed_at) values ($guild, $user, 9, 0, 0)")
        sql("insert into table_data_deletion_request (ddr_user_id, ddr_guild_id, ddr_requested_at) values ($user, $guild, 0)")
        sql("insert into table_feedback (pk_fdb_id, fdb_guild_id, fdb_category, fdb_author_id, fdb_title, fdb_text, fdb_status, fdb_created_at) values ($guild, $guild, 0, $user, 'a', 'b', 0, 0)")
        sql("insert into table_feedback_vote (fbv_feedback_id, fbv_user_id, fbv_in_favor) values ($guild, $user, true)")
        sql("insert into table_ticket (tkt_guild_id, tkt_panel_title, tkt_team_role_ids, tkt_mode, tkt_parent_id, tkt_opener_id, tkt_opened_at) values ($guild, 'a', '', 0, 1, $user, 0)")
        sql("insert into table_reaction_role_container (rrc_guild_id, rrc_title) values ($guild, 'a')")
    }

    @Test
    fun `everything is deleted 30 days after leaving, other servers keep theirs`() = runBlocking<Unit> {
        fill(1, user = 100)
        fill(2, user = 200)
        // Also on server 2, so their name is still needed.
        sql("insert into table_user (pk_usr_id, usr_username) values (300, 'both')")
        listOf(1, 2).forEach { sql("insert into table_member (pk_fk_mbr_user_id, pk_fk_mbr_guild_id) values (300, $it)") }

        service.markLeft(1)
        time += Duration.ofDays(29)
        // Leaving again does not start the period anew.
        service.markLeft(1)
        service.deleteExpired { false }
        assertEquals(listOf(1L, 2L), guildIds())

        time += Duration.ofDays(1)
        service.deleteExpired { false }

        assertEquals(listOf(2L), guildIds())
        // 0 stands for erased users.
        assertEquals(listOf(0L, 9L, 200L, 300L), longs("select pk_usr_id from table_user order by 1"))
        mapOf(
            "table_moderation_log" to "ml_guild_id", "table_data_deletion_request" to "ddr_guild_id",
            "table_feedback" to "fdb_guild_id", "table_feedback_vote" to "fbv_feedback_id",
            "table_ticket" to "tkt_guild_id", "table_reaction_role_container" to "rrc_guild_id"
        ).forEach { (table, column) -> assertEquals(listOf(2L), longs("select $column from $table"), table) }
    }

    @Test
    fun `a server the bot is in again is kept`() = runBlocking<Unit> {
        listOf(1L, 2L, 3L).forEach { guild(it) }
        listOf(1L, 2L, 3L).forEach { service.markLeft(it) }
        service.markPresent(1)
        time += Duration.ofDays(31)

        service.deleteExpired { it == 2L }
        assertEquals(listOf(1L, 2L), guildIds())

        service.deleteExpired { false }
        assertEquals(listOf(1L, 2L), guildIds())
    }

    @Test
    fun `the start catches up on servers left or joined while offline`() = runBlocking<Unit> {
        listOf(1L, 2L, 3L).forEach { guild(it) }
        service.markLeft(1)

        // 1 was joined again, 2 was left, 3 belongs to another shard.
        service.reconcile(present = setOf(1L)) { it != 3L }

        assertEquals(listOf(2L), longs("select pk_gld_id from table_guild where gld_left_at is not null"))
    }

    @Test
    fun `a deleted server can be saved again right away`() = runBlocking<Unit> {
        val jdaGuild = mockk<JDAGuild> {
            every { idLong } returns 1L
            every { name } returns "Test"
            every { iconId } returns null
            every { ownerIdLong } returns 1L
        }
        guilds.save(jdaGuild)
        service.markLeft(1)
        time += Duration.ofDays(31)
        service.deleteExpired { false }
        assertEquals(emptyList<Long>(), guildIds())

        guilds.save(jdaGuild)
        assertEquals(listOf(1L), guildIds())
    }

    /** Fails if a new table refers to users or servers and the deletion does not know it yet. */
    @Test
    fun `all columns which refer to users and servers are covered`() {
        val users = mutableSetOf<String>()
        val keys = connection.metaData.getExportedKeys(null, null, "table_user")
        while (keys.next()) users += "${keys.getString("FKTABLE_NAME")}.${keys.getString("FKCOLUMN_NAME")}"
        assertEquals(users, GuildRetentionService.userColumns)

        val withKey = mutableSetOf<String>()
        val guildKeys = connection.metaData.getExportedKeys(null, null, "table_guild")
        while (guildKeys.next()) withKey += guildKeys.getString("FKTABLE_NAME")
        val columns = connection.metaData.getColumns(null, "public", null, "%guild_id")
        val withoutKey = mutableSetOf<String>()
        while (columns.next()) columns.getString("TABLE_NAME").let { if (it !in withKey) withoutKey += it }
        assertEquals(setOf("table_reaction_role_container"), withoutKey)
    }

    private companion object {
        val versionOrder = Comparator<List<Int>> { a, b ->
            a.zip(b).map { (x, y) -> x.compareTo(y) }.firstOrNull { it != 0 } ?: 0
        }
    }
}
