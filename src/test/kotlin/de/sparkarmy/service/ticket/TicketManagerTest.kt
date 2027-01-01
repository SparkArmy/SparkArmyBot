package de.sparkarmy.service.ticket

import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.ticket.TicketManager.Problem
import de.sparkarmy.service.ticket.TicketService.Panel
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.slot
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.PermissionOverride
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.managers.channel.concrete.ThreadChannelManager
import net.dv8tion.jda.api.requests.RestAction
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.requests.restaction.PermissionOverrideAction
import net.dv8tion.jda.api.requests.restaction.ThreadChannelAction
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.restaction.MessageEditAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: tickets against a mocked server. */
class TicketManagerTest {

    private val db = testDb()
    private val service = TicketService(db)
    private val manager = TicketManager(service, PersistenceService(db), LoggingService(db), LogMessageSender())

    private fun <T> done(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)

    private fun sendAction(works: Boolean = true) = mockk<MessageCreateAction> {
        every { setAllowedMentions(any()) } returns this
        every { mentionUsers(*longArrayOf(OPENER)) } returns this
        every { mentionRoles(*anyLongVararg()) } returns this
        every { submit(true) } returns
            if (works) done(mockk<Message>()) else CompletableFuture.failedFuture(IllegalStateException("rejected"))
    }

    private fun restAction() = mockk<RestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }

    private val threadManager = mockk<ThreadChannelManager> {
        every { setLocked(any()) } returns this
        every { setArchived(any()) } returns this
        every { submit(true) } returns CompletableFuture.completedFuture(null)
    }
    private val thread = mockk<ThreadChannel> {
        val add = restAction()
        val deleted = mockk<AuditableRestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }
        val send = sendAction()
        every { idLong } returns TICKET_CHANNEL
        every { addThreadMemberById(any<Long>()) } returns add
        every { sendMessage(any<MessageCreateData>()) } returns send
        every { delete() } returns deleted
        every { this@mockk.manager } returns threadManager
    }
    private val panelChannel = mockk<TextChannel> {
        val create = mockk<ThreadChannelAction> {
            every { setInvitable(false) } returns this
            every { setAutoArchiveDuration(any()) } returns this
            every { submit(true) } returns done(thread)
        }
        every { createThreadChannel(any(), true) } returns create
    }
    private val teamRole = mockk<Role> {
        every { idLong } returns TEAM_ROLE
        every { isMentionable } returns true
        every { hasPermission(panelChannel, Permission.VIEW_CHANNEL) } returns true
    }
    private val guild = mockk<Guild> {
        every { idLong } returns GUILD
        every { selfMember.idLong } returns SELF
        every { selfMember.hasPermission(panelChannel, *anyVararg<Permission>()) } returns true
        every { getTextChannelById(PANEL_CHANNEL) } returns panelChannel
        every { getRoleById(TEAM_ROLE) } returns teamRole
        every { hint(GuildMessageChannel::class); getChannelById(GuildMessageChannel::class.java, TICKET_CHANNEL) } returns thread
    }
    private val buttons = object : TicketManager.Buttons {
        override suspend fun ticket(ticketId: Long): List<ActionRowChildComponent> = listOf(Button.primary("a", "a"))
        override suspend fun join(ticketId: Long): ActionRowChildComponent = Button.primary("b", "b")
    }

    private fun member(id: Long, vararg roles: Role) = mockk<Member> {
        every { idLong } returns id
        every { user.name } returns "user$id"
        every { this@mockk.roles } returns roles.toList()
        every { hasPermission(Permission.ADMINISTRATOR) } returns false
        every { hasPermission(panelChannel, Permission.MESSAGE_SEND_IN_THREADS) } returns true
    }

    private val opener = member(OPENER)
    private val supporter = member(SUPPORTER, teamRole)

    private suspend fun panel(mode: TicketMode = TicketMode.THREAD) = service.savePanel(
        Panel(
            guildId = GUILD, channelId = PANEL_CHANNEL, mode = mode, teamRoleIds = setOf(TEAM_ROLE),
            title = "Support", description = "text", buttonLabel = "open"
        )
    )

    /** A stored ticket which is held in [thread], or in whatever the server returns for its channel. */
    private suspend fun ticket(mode: TicketMode = TicketMode.THREAD): TicketService.Ticket {
        val id = service.createTicket(panel(mode), OPENER).id
        service.setChannel(id, TICKET_CHANNEL)
        return reload(id)
    }

    private suspend fun reload(id: Long) = service.findTicket(id, GUILD)!!

    @Test
    fun `opens a private thread, but only one per user and panel`() = runBlocking<Unit> {
        val panel = panel()
        val first = manager.open(guild, panel, opener, listOf("Who?" to "me"), buttons)
        assertNull(first.problem)
        assertEquals(TICKET_CHANNEL, first.channelId)
        verify { thread.addThreadMemberById(OPENER) }
        // Greeting and answers.
        verify(exactly = 2) { thread.sendMessage(any<MessageCreateData>()) }

        val second = manager.open(guild, panel, opener, emptyList(), buttons)
        assertEquals(TicketManager.OpenResult(Problem.ALREADY_OPEN, TICKET_CHANNEL), second)
    }

    @Test
    fun `a ticket which cannot be set up leaves nothing behind`() = runBlocking<Unit> {
        val broken = sendAction(works = false)
        every { thread.sendMessage(any<MessageCreateData>()) } returns broken
        val panel = panel()
        assertEquals(Problem.FAILED, manager.open(guild, panel, opener, emptyList(), buttons).problem)
        assertEquals(0, service.findOpen(panel.id, OPENER).size)
        verify { thread.delete() }
    }

    @Test
    fun `tells why threads would not work`() = runBlocking<Unit> {
        val panel = panel()
        assertNull(manager.checkPanel(guild, panel))
        every { teamRole.isMentionable } returns false
        every { guild.selfMember.hasPermission(panelChannel, Permission.MESSAGE_MENTION_EVERYONE) } returns false
        assertEquals(Problem.ROLES_NOT_MENTIONABLE, manager.checkPanel(guild, panel))
        every { teamRole.hasPermission(panelChannel, Permission.VIEW_CHANNEL) } returns false
        assertEquals(Problem.TEAM_CANNOT_SEE, manager.checkPanel(guild, panel))
    }

    @Test
    fun `only the team can claim, assign and reopen`() = runBlocking<Unit> {
        val ticket = ticket()
        assertEquals(Problem.NOT_TEAM, manager.claim(guild, ticket, opener))
        assertEquals(Problem.NOT_TEAM, manager.assign(guild, ticket, opener, supporter))
        assertEquals(Problem.TARGET_NOT_TEAM, manager.assign(guild, ticket, supporter, opener))
        assertEquals(Problem.NOT_TEAM, manager.reopen(guild, ticket, opener))
        assertNull(manager.claim(guild, ticket, supporter))
        assertEquals(SUPPORTER, reload(ticket.id).handlerId)
    }

    @Test
    fun `closing locks and archives the thread, reopening undoes both`() = runBlocking<Unit> {
        val ticket = ticket()
        assertEquals(Problem.NOT_TEAM, manager.close(guild, ticket, member(99L), null))
        assertNull(manager.close(guild, ticket, supporter, "done"))
        assertTrue(manager.lock(guild, ticket))
        assertTrue(reload(ticket.id).closed)

        assertNull(manager.reopen(guild, reload(ticket.id), supporter))
        assertFalse(reload(ticket.id).closed)
        verifyOrder {
            threadManager.setLocked(true)
            threadManager.setArchived(true)
            threadManager.setArchived(false)
            threadManager.setLocked(false)
        }
    }

    @Test
    fun `the opener can only close the ticket if the team asked`() = runBlocking<Unit> {
        val ticket = ticket()
        assertEquals(Problem.NOT_TEAM, manager.close(guild, ticket, opener, null))
        assertEquals(Problem.NOT_TEAM, manager.close(guild, ticket, member(99L), null, requested = true))
        assertFalse(reload(ticket.id).closed)
        assertNull(manager.close(guild, ticket, opener, null, requested = true))
        assertTrue(reload(ticket.id).closed)
    }

    @Test
    fun `in a claimed channel the rest of the team can only read`() = runBlocking<Unit> {
        fun action() = mockk<PermissionOverrideAction> {
            every { grant(*anyVararg<Permission>()) } returns this
            every { grant(any<Collection<Permission>>()) } returns this
            every { deny(*anyVararg<Permission>()) } returns this
            every { submit(true) } returns done(mockk())
        }
        val teamAccess = action()
        val openerAccess = action()
        val handlerAccess = action()
        fun override(id: Long, isMember: Boolean, action: PermissionOverrideAction) = mockk<PermissionOverride> {
            every { idLong } returns id
            every { isMemberOverride } returns isMember
            every { this@mockk.manager } returns action
        }
        val teamOverride = override(TEAM_ROLE, false, teamAccess)
        val openerOverride = override(OPENER, true, openerAccess)
        val send = sendAction()
        val channel = mockk<TextChannel> {
            every { guild } returns this@TicketManagerTest.guild
            every { permissionOverrides } returns listOf(teamOverride, openerOverride)
            every { memberPermissionOverrides } returns listOf(openerOverride)
            every { upsertPermissionOverride(supporter) } returns handlerAccess
            every { sendMessage(any<MessageCreateData>()) } returns send
        }
        every { hint(GuildMessageChannel::class); guild.getChannelById(GuildMessageChannel::class.java, TICKET_CHANNEL) } returns channel

        val ticket = ticket(TicketMode.CHANNEL)
        assertNull(manager.claim(guild, ticket, supporter))
        verify { teamAccess.deny(Permission.MESSAGE_SEND) }
        verify { openerAccess.grant(Permission.MESSAGE_SEND) }
        verify { handlerAccess.grant(any<Collection<Permission>>()) }

        assertNull(manager.release(guild, reload(ticket.id), supporter))
        verify { teamAccess.grant(Permission.MESSAGE_SEND) }

        // Closed: nobody but the bot.
        assertTrue(manager.lock(guild, reload(ticket.id)))
        verify { openerAccess.deny(Permission.MESSAGE_SEND) }
    }

    // Added: multi panels.

    private fun postedMessage(id: Long) {
        val sent = mockk<Message> { every { idLong } returns id }
        val action = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns done(sent)
        }
        every { panelChannel.sendMessage(any<MessageCreateData>()) } returns action
    }

    private fun multi(vararg panels: Panel) = TicketService.MultiPanel(
        guildId = GUILD, channelId = PANEL_CHANNEL, title = "Help", description = "text",
        panelIds = panels.mapTo(linkedSetOf()) { it.id }
    )

    @Test
    fun `a multi panel is posted once, then changed`() = runBlocking<Unit> {
        postedMessage(50L)
        val edited = slot<MessageEditData>()
        val edit = mockk<MessageEditAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns done(mockk())
        }
        every { panelChannel.editMessageById(50L, capture(edited)) } returns edit
        val saved = service.saveMultiPanel(multi(panel(), panel()))
        val rows = List(7) { Button.primary("id$it", "label$it") }.chunked(5)

        assertTrue(manager.publishMultiPanel(guild, saved, rows))
        val stored = service.findMultiPanel(saved.id, GUILD)!!
        assertEquals(saved.copy(messageId = 50L), stored)
        assertNull(service.findMultiPanel(saved.id, GUILD + 1))

        assertTrue(manager.publishMultiPanel(guild, stored.copy(title = "New"), rows))
        verify(exactly = 1) { panelChannel.sendMessage(any<MessageCreateData>()) }
        val json = edited.captured.toData().toString()
        assertTrue("New" in json && "label0" in json && "label6" in json)
    }

    @Test
    fun `panels of a multi panel lose their message and do not get it back by editing`() = runBlocking<Unit> {
        postedMessage(51L)
        val deletion = mockk<AuditableRestAction<Void>> { every { submit(true) } returns CompletableFuture.completedFuture(null) }
        every { panelChannel.deleteMessageById(any<Long>()) } returns deletion
        val button = Button.primary("a", "a")
        val panel = panel()
        assertTrue(manager.publishPanel(guild, panel, button))
        val multi = service.saveMultiPanel(multi(panel, panel()))

        manager.hidePanel(guild, service.findPanel(panel.id, GUILD)!!)
        verify(exactly = 1) { panelChannel.deleteMessageById(51L) }
        assertTrue(manager.publishPanel(guild, service.findPanel(panel.id, GUILD)!!, button))
        // Deleted by hand while the modal was open.
        val unknown = mockk<ErrorResponseException> { every { errorResponse } returns ErrorResponse.UNKNOWN_MESSAGE }
        val edit = mockk<MessageEditAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns CompletableFuture.failedFuture(unknown)
        }
        every { panelChannel.editMessageById(51L, any<MessageEditData>()) } returns edit
        assertTrue(manager.publishPanel(guild, panel.copy(messageId = 51L), button))
        verify(exactly = 1) { panelChannel.sendMessage(any<MessageCreateData>()) }
        assertNull(service.findPanel(panel.id, GUILD)!!.messageId)

        // Without the multi panel nobody could open tickets any more.
        manager.deleteMultiPanel(guild, multi)
        assertTrue(manager.publishPanel(guild, service.findPanel(panel.id, GUILD)!!, button))
        verify(exactly = 2) { panelChannel.sendMessage(any<MessageCreateData>()) }
    }

    @Test
    fun `equal button labels are replaced by the titles`() = runBlocking<Unit> {
        val panel = panel()
        val labels = TicketMessages.buttonLabels(
            listOf(panel.copy(title = "A"), panel.copy(title = "B".repeat(100), buttonLabel = "OPEN"), panel.copy(buttonLabel = "Report"))
        )
        assertEquals(listOf("A", "B".repeat(80), "Report"), labels)
    }

    private companion object {
        const val GUILD = 1L
        const val PANEL_CHANNEL = 2L
        const val TICKET_CHANNEL = 3L
        const val TEAM_ROLE = 4L
        const val SELF = 5L
        const val OPENER = 10L
        const val SUPPORTER = 20L
    }
}
