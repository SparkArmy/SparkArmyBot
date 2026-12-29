package de.sparkarmy.service.ticket

import de.sparkarmy.data.cache.UserCacheView
import de.sparkarmy.database.entity.TicketEntity
import de.sparkarmy.database.entity.User
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.gdpr.GdprService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.service.ticket.TicketService.Panel
import de.sparkarmy.testDb
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Added: stored panels and tickets. */
class TicketServiceTest {

    private val db = testDb()
    private val service = TicketService(db)
    private val draft = Panel(
        guildId = 1L, channelId = 2L, mode = TicketMode.THREAD, teamRoleIds = setOf(3L, 4L),
        title = "Support", description = "text", buttonLabel = "open", questions = listOf("Who?", "What?")
    )

    @Test
    fun `panels are saved, changed and only found on their server`() = runBlocking<Unit> {
        val saved = service.savePanel(draft)
        assertEquals(draft.copy(id = saved.id), service.findPanel(saved.id, 1L))
        assertNull(service.findPanel(saved.id, 99L))

        val changed = saved.copy(mode = TicketMode.CHANNEL, questions = emptyList(), teamRoleIds = setOf(5L))
        service.savePanel(changed)
        assertEquals(listOf(changed), service.listPanels(1L))
    }

    @Test
    fun `only the first claim counts, and closed tickets cannot be claimed`() = runBlocking<Unit> {
        val ticket = service.createTicket(service.savePanel(draft), 10L)
        assertTrue(service.claim(ticket.id, 20L))
        assertFalse(service.claim(ticket.id, 21L))
        assertEquals(20L, service.findTicket(ticket.id, 1L)?.handlerId)

        service.setHandler(ticket.id, null)
        assertTrue(service.close(ticket.id, 10L, null))
        assertFalse(service.close(ticket.id, 20L, null))
        assertFalse(service.claim(ticket.id, 21L))
    }

    @Test
    fun `closed tickets are not open until they are reopened`() = runBlocking<Unit> {
        val panel = service.savePanel(draft)
        val ticket = service.createTicket(panel, 10L)
        assertEquals(1, service.findOpen(panel.id, 10L).size)
        assertEquals(0, service.findOpen(panel.id, 11L).size)
        service.close(ticket.id, 10L, "done")
        assertEquals(0, service.findOpen(panel.id, 10L).size)
        service.reopen(ticket.id)
        assertEquals(1, service.findOpen(panel.id, 10L).size)
    }

    @Test
    fun `erasing a user keeps the ticket without them`() = runBlocking<Unit> {
        db.doTransaction { User.new(10L) { username = "opener" } }
        val panel = service.savePanel(draft)
        val own = service.createTicket(panel, 10L)
        service.close(own.id, 10L, "personal")
        val handled = service.createTicket(panel, 11L)
        service.claim(handled.id, 10L)

        GdprService(db, MessageCache(), UserCacheView(db)).eraseUserData(10L, 1L)

        db.doTransaction {
            val ownRow = TicketEntity[own.id]
            assertNull(ownRow.openerId)
            assertNull(ownRow.closedBy)
            assertNull(ownRow.closeReason)
            assertNull(TicketEntity[handled.id].handlerId)
            assertEquals(11L, TicketEntity[handled.id].openerId)
        }
    }
}
