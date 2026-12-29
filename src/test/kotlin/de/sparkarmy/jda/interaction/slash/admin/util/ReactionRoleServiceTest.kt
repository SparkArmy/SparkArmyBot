package de.sparkarmy.jda.interaction.slash.admin.util

import de.sparkarmy.database.entity.ReactionRole
import de.sparkarmy.database.entity.ReactionRoleContainer
import de.sparkarmy.database.entity.ReactionRolePublishedMessage
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleService.PostedMessage
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.sql.DriverManager
import java.util.concurrent.CompletableFuture

/** Added: published reaction roles, their titles and messages. */
class ReactionRoleServiceTest {

    private val db = testDb()
    private val service = ReactionRoleService(db)

    /** Knows the messages [ids]; any other is answered with [otherwise]. */
    private fun channel(vararg ids: Long, otherwise: ErrorResponse = ErrorResponse.UNKNOWN_MESSAGE) = mockk<TextChannel> {
        val works = mockk<AuditableRestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }
        val error = mockk<ErrorResponseException>(relaxed = true) { every { errorResponse } returns otherwise }
        val fails = mockk<AuditableRestAction<Void>> { every { submit(true) } returns CompletableFuture.failedFuture(error) }
        every { deleteMessageById(any<Long>()) } answers { if (firstArg<Long>() in ids) works else fails }
    }

    private fun guild(vararg channels: Pair<Long, TextChannel?>) = mockk<Guild> {
        every { idLong } returns GUILD
        channels.forEach { (id, channel) -> every { getTextChannelById(id) } returns channel }
    }

    private suspend fun draft(group: String, guild: Long = GUILD) {
        db.doTransaction {
            for (role in listOf(ROLE_A, ROLE_B)) ReactionRole.new {
                guildId = EntityID(guild, Guilds)
                messageId = 0
                channelId = 0
                roleId = role
                draftGroupId = group
            }
        }
        service.saveContainer(guild, group, group, null)
    }

    /** Two roles, published as [messages]. */
    private suspend fun publish(group: String, vararg messages: PostedMessage) {
        draft(group)
        service.markPublished(group, messages.toList())
    }

    @Test
    fun `is found by each of its messages, but only on its server`() = runBlocking<Unit> {
        publish("one", PostedMessage(1, 11), PostedMessage(2, 22))
        val group = service.find(GUILD, 11)
        assertEquals(setOf(ROLE_A, ROLE_B), group?.roleIds?.toSet())
        assertEquals(group, service.find(GUILD, 22))
        assertNull(service.find(GUILD, 0))
        assertNull(service.find(99, 11))
    }

    @Test
    fun `deletes entries and messages, and leaves others alone`() = runBlocking<Unit> {
        publish("one", PostedMessage(1, 11), PostedMessage(2, 22))
        publish("other", PostedMessage(1, 33))
        val first = channel(11)
        val second = channel(22)
        assertEquals(emptySet<PostedMessage>(), service.deleteAll(guild(1L to first, 2L to second), service.find(GUILD, 22)!!))

        verify { first.deleteMessageById(11L) }
        verify { second.deleteMessageById(22L) }
        assertNull(service.find(GUILD, 11))
        assertNotNull(service.find(GUILD, 33))
        db.doTransaction {
            assertEquals(2, ReactionRole.all().count())
            assertEquals(2, ReactionRolePublishedMessage.all().count())
            assertEquals(listOf("other"), ReactionRoleContainer.all().map { it.title })
        }
    }

    @Test
    fun `finds messages whose channels were mixed up when saving`() = runBlocking<Unit> {
        publish("one", PostedMessage(1, 22), PostedMessage(2, 11))
        val left = service.deleteAll(guild(1L to channel(11), 2L to channel(22)), service.find(GUILD, 11)!!)
        assertEquals(emptySet<PostedMessage>(), left)
    }

    @Test
    fun `reports only messages which may still be there`() = runBlocking<Unit> {
        publish("one", PostedMessage(1, 11))
        publish("two", PostedMessage(2, 22))
        publish("three", PostedMessage(3, 33))
        val guild = guild(1L to channel(), 2L to null, 3L to channel(otherwise = ErrorResponse.MISSING_ACCESS))
        assertEquals(emptySet<PostedMessage>(), service.deleteAll(guild, service.find(GUILD, 11)!!))
        assertEquals(emptySet<PostedMessage>(), service.deleteAll(guild, service.find(GUILD, 22)!!))
        assertEquals(setOf(PostedMessage(3, 33)), service.deleteAll(guild, service.find(GUILD, 33)!!))
        assertNull(service.find(GUILD, 33))
    }

    @Test
    fun `removes a single role`() = runBlocking<Unit> {
        publish("one", PostedMessage(1, 11))
        service.deleteRole(service.find(GUILD, 11)!!, ROLE_A)
        assertEquals(listOf(ROLE_B), service.find(GUILD, 11)?.roleIds)
    }

    @Test
    fun `a second reaction role in the same channel is not published yet`() = runBlocking<Unit> {
        publish("one", PostedMessage(1, 11))
        draft("two")
        assertTrue(service.isPublished("one"))
        assertFalse(service.isPublished("two"))
    }

    @Test
    fun `drafts of several servers keep their own titles`() = runBlocking<Unit> {
        draft("one")
        draft("two")
        draft("three", guild = 2L)
        service.saveContainer(GUILD, "one", "changed", "text")
        assertEquals("changed", service.findContainer(GUILD, "one")?.title)
        assertEquals("two", service.findContainer(GUILD, "two")?.title)
        assertEquals("three", service.findContainer(2L, "three")?.title)
        assertNull(service.findContainer(GUILD, "three"))
    }

    @Test
    fun `lists what is published with all its messages`() = runBlocking<Unit> {
        publish("one", PostedMessage(1, 11), PostedMessage(2, 22))
        draft("two")
        val group = service.list(GUILD).single()
        assertEquals(setOf(PostedMessage(1, 11), PostedMessage(2, 22)), group.allMessages)
        assertEquals(listOf(ROLE_A, ROLE_B), group.roleIds)
    }

    /** Runs the real migration, as it changes existing data. */
    @Test
    fun `the migration gives existing titles to their groups`() {
        val sql = javaClass.getResource("/db/migration/V0.5.1.0__reaction_role_container_per_draft.sql")!!.readText()
        DriverManager.getConnection("jdbc:h2:mem:migration;MODE=PostgreSQL").use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("""
                    create table table_reaction_role (pk_rr_id bigint, fk_rr_guild_id bigint,
                        rr_draft_group_id varchar(255), rr_status varchar(50), rr_source_message_id bigint);
                    create table table_reaction_role_published_message (reaction_role_id bigint, message_id bigint);
                    create table table_reaction_role_container (rrc_guild_id bigint, rrc_message_id bigint not null unique);
                    insert into table_reaction_role values (1, 1, 'first', 'PUBLISHED', 11), (2, 1, 'second', 'PUBLISHED', null),
                        (3, 1, 'old draft', 'DRAFT', null), (4, 1, 'draft', 'DRAFT', null), (5, 2, 'elsewhere', 'DRAFT', null);
                    insert into table_reaction_role_published_message values (1, 11), (2, 22);
                    insert into table_reaction_role_container values (1, 11), (1, 22), (1, 0), (1, 99);
                """)
                statement.execute(sql)
                val rows = statement.executeQuery("select rrc_message_id, rrc_draft_group_id from table_reaction_role_container")
                val groups = buildMap { while (rows.next()) put(rows.getObject(1), rows.getString(2)) }
                assertEquals(mapOf(11L to "first", 22L to "second", null to "draft", 99L to null), groups)
            }
        }
    }

    private companion object {
        const val GUILD = 1L
        const val ROLE_A = 5L
        const val ROLE_B = 6L
    }
}
