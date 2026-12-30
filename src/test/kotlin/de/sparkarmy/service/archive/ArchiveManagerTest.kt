package de.sparkarmy.service.archive

import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.archive.ArchiveManager.Companion.WRITE
import de.sparkarmy.service.archive.ArchiveManager.Problem
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.ticket.TicketService
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.PermissionOverride
import net.dv8tion.jda.api.entities.channel.concrete.Category
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.managers.channel.concrete.TextChannelManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: archiving against a channel which remembers its permissions. */
class ArchiveManagerTest {

    private data class Rights(val allow: Long, val deny: Long, val member: Boolean)

    private val db = testDb()
    private val service = ArchiveService(db)
    private val tickets = TicketService(db)
    private val manager =
        ArchiveManager(service, tickets, PersistenceService(db), LoggingService(db), LogMessageSender())

    private val former = category(FORMER)
    private val archive = category(ARCHIVE)

    // What is requested only takes effect with submit, as in Discord.
    private var rights = mapOf<Long, Rights>()
    private var parent: Category? = former
    private var newRights = mutableMapOf<Long, Rights>()
    private var newParent: Category? = null
    private var works = true

    private val channelManager = mockk<TextChannelManager> {
        every { setParent(any()) } answers { newParent = firstArg(); self as TextChannelManager }
        every { putRolePermissionOverride(any(), any<Long>(), any<Long>()) } answers { put(false, firstArg(), secondArg(), thirdArg()) }
        every { putMemberPermissionOverride(any(), any<Long>(), any<Long>()) } answers { put(true, firstArg(), secondArg(), thirdArg()) }
        every { removePermissionOverride(any<Long>()) } answers { newRights.remove(firstArg<Long>()); self as TextChannelManager }
        every { submit(true) } answers {
            if (works) {
                rights = newRights.toMap()
                parent = newParent
                CompletableFuture.completedFuture(null)
            } else CompletableFuture.failedFuture(IllegalStateException("rejected"))
        }
    }

    private fun io.mockk.MockKAnswerScope<*, *>.put(member: Boolean, id: Long, allow: Long, deny: Long): TextChannelManager {
        newRights[id] = Rights(allow, deny, member)
        return self as TextChannelManager
    }

    private val guild = mockk<Guild> {
        every { idLong } returns GUILD
        every { selfMember.idLong } returns SELF
        every { selfMember.hasPermission(any<net.dv8tion.jda.api.entities.channel.middleman.GuildChannel>(), *anyVararg<Permission>()) } returns true
        every { getCategoryById(FORMER) } returns former
        every { getCategoryById(ARCHIVE) } returns archive
    }
    private val channel = mockk<TextChannel> {
        every { idLong } returns CHANNEL
        every { guild } returns this@ArchiveManagerTest.guild
        every { parentCategory } answers { parent }
        every { parentCategoryIdLong } answers { parent?.idLong ?: 0L }
        every { this@mockk.manager } answers { newRights = rights.toMutableMap(); channelManager }
        every { permissionOverrides } answers {
            rights.map { (id, value) ->
                mockk<PermissionOverride> {
                    every { idLong } returns id
                    every { allowedRaw } returns value.allow
                    every { deniedRaw } returns value.deny
                    every { isMemberOverride } returns value.member
                }
            }
        }
    }

    private fun category(id: Long, size: Int = 1) = mockk<Category> {
        every { idLong } returns id
        every { name } returns "category"
        every { channels } returns List(size) { mockk() }
    }

    private fun prepare() = runBlocking { manager.setCategory(guild, archive, 9L) }

    @Test
    fun `an archived channel is read-only, keeps who can see it, and can be restored`() = runBlocking<Unit> {
        prepare()
        val before = mapOf(
            GUILD to Rights(0L, VIEW, false),
            TEAM to Rights(VIEW or SEND, 0L, false),
            MEMBER to Rights(VIEW or SEND, REACT, true),
            READER to Rights(VIEW, SEND, false)
        )
        rights = before

        assertNull(manager.archive(guild, channel, 9L))
        assertEquals(archive, parent)
        assertEquals(Rights(0L, VIEW or WRITE, false), rights[GUILD])
        assertEquals(Rights(VIEW, 0L, false), rights[TEAM])
        assertEquals(Rights(VIEW, REACT, true), rights[MEMBER])
        assertEquals(before[READER], rights[READER])
        // Otherwise the bot could not give these permissions back.
        assertEquals(Rights(WRITE, 0L, true), rights[SELF])
        assertEquals(Problem.ALREADY_ARCHIVED, manager.archive(guild, channel, 9L))

        assertEquals(ArchiveManager.RestoreResult(null, false), manager.restore(guild, channel, 9L))
        assertEquals(before, rights)
        assertEquals(former, parent)
        assertEquals(Problem.NOT_ARCHIVED, manager.restore(guild, channel, 9L).problem)
    }

    @Test
    fun `restoring keeps other changes and copes with what is gone`() = runBlocking<Unit> {
        prepare()
        rights = mapOf(TEAM to Rights(VIEW or SEND, 0L, false), MEMBER to Rights(SEND, 0L, true))
        manager.archive(guild, channel, 9L)
        // The member was removed, and the team may not see the channel any more.
        rights = rights - MEMBER + (TEAM to Rights(0L, VIEW, false))
        every { guild.getCategoryById(FORMER) } returns null

        assertEquals(ArchiveManager.RestoreResult(null, withoutCategory = true), manager.restore(guild, channel, 9L))
        assertEquals(mapOf(TEAM to Rights(SEND, VIEW, false)), rights)
        assertNull(parent)
    }

    @Test
    fun `nothing is remembered if Discord refuses`() = runBlocking<Unit> {
        prepare()
        works = false
        assertEquals(Problem.FAILED, manager.archive(guild, channel, 9L))
        assertNull(service.find(CHANNEL))
        works = true
        assertNull(manager.archive(guild, channel, 9L))
        works = false
        assertEquals(Problem.FAILED, manager.restore(guild, channel, 9L).problem)
        assertEquals(FORMER, service.find(CHANNEL)?.categoryId)
    }

    @Test
    fun `explains why a channel cannot be archived`() = runBlocking<Unit> {
        assertEquals(Problem.NO_CATEGORY, manager.archive(guild, channel, 9L))
        prepare()
        every { guild.getCategoryById(ARCHIVE) } returns null
        assertEquals(Problem.CATEGORY_GONE, manager.archive(guild, channel, 9L))
        val full = category(ARCHIVE, size = 50)
        every { guild.getCategoryById(ARCHIVE) } returns full
        assertEquals(Problem.CATEGORY_FULL, manager.archive(guild, channel, 9L))
        every { guild.getCategoryById(ARCHIVE) } returns archive
        every { guild.selfMember.hasPermission(channel, *anyVararg<Permission>()) } returns false
        assertEquals(Problem.BOT_PERMISSIONS, manager.archive(guild, channel, 9L))
        verify(exactly = 0) { channelManager.submit(true) }
    }

    @Test
    fun `open tickets are not archived, closed ones are`() = runBlocking<Unit> {
        prepare()
        val panel = tickets.savePanel(
            TicketService.Panel(
                guildId = GUILD, channelId = 5L, mode = TicketMode.CHANNEL, teamRoleIds = setOf(TEAM),
                title = "Help", description = "Click", buttonLabel = "Open"
            )
        )
        val ticket = tickets.createTicket(panel, MEMBER)
        tickets.setChannel(ticket.id, CHANNEL)
        assertEquals(Problem.OPEN_TICKET, manager.archive(guild, channel, 9L))
        tickets.close(ticket.id, 9L, null)
        assertNull(manager.archive(guild, channel, 9L))
    }

    // Added: archiving only looked at the channel itself and locked tickets in its threads.
    @Test
    fun `open tickets in threads prevent archiving, unless the thread is deleted`() = runBlocking<Unit> {
        prepare()
        val draft = TicketService.Panel(
            guildId = GUILD, channelId = CHANNEL, mode = TicketMode.THREAD, teamRoleIds = setOf(TEAM),
            title = "Help", description = "Click", buttonLabel = "Open"
        )
        // Tickets with an own channel do not depend on the channel of the panel.
        val other = tickets.createTicket(tickets.savePanel(draft.copy(mode = TicketMode.CHANNEL)), MEMBER)
        tickets.setChannel(other.id, 31L)
        assertEquals(emptyList<Any>(), tickets.findOpenThreads(CHANNEL))
        val ticket = tickets.createTicket(tickets.savePanel(draft), MEMBER)
        tickets.setChannel(ticket.id, THREAD)

        every { guild.getThreadChannelById(THREAD) } returns mockk()
        assertEquals(Problem.OPEN_TICKET, manager.archive(guild, channel, 9L))

        // Archived by Discord for inactivity, then a failed request.
        every { guild.getThreadChannelById(THREAD) } returns null
        val thread = mockk<ThreadChannel> { every { idLong } returns THREAD }
        every { channel.retrieveArchivedPrivateThreadChannels().takeAsync(any()) } returns
            CompletableFuture.completedFuture(listOf(thread))
        assertEquals(Problem.OPEN_TICKET, manager.archive(guild, channel, 9L))
        every { channel.retrieveArchivedPrivateThreadChannels().takeAsync(any()) } returns
            CompletableFuture.failedFuture(IllegalStateException("rejected"))
        assertEquals(Problem.OPEN_TICKET, manager.archive(guild, channel, 9L))
        verify(exactly = 0) { channelManager.submit(true) }

        // Closed tickets do not even cause a request, which would still fail here.
        tickets.close(ticket.id, 9L, null)
        assertNull(manager.archive(guild, channel, 9L))
        manager.restore(guild, channel, 9L)

        tickets.reopen(ticket.id)
        every { channel.retrieveArchivedPrivateThreadChannels().takeAsync(any()) } returns
            CompletableFuture.completedFuture(emptyList())
        assertNull(manager.archive(guild, channel, 9L))
    }

    private companion object {
        const val GUILD = 1L
        const val SELF = 2L
        const val TEAM = 3L
        const val MEMBER = 4L
        const val READER = 6L
        const val FORMER = 10L
        const val ARCHIVE = 11L
        const val CHANNEL = 20L
        const val THREAD = 30L
        val VIEW = Permission.VIEW_CHANNEL.rawValue
        val SEND = Permission.MESSAGE_SEND.rawValue
        val REACT = Permission.MESSAGE_ADD_REACTION.rawValue
    }
}
