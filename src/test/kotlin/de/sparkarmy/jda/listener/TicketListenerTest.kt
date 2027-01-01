package de.sparkarmy.jda.listener

import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.ticket.TicketMode
import de.sparkarmy.service.feature.FeatureService
import de.sparkarmy.service.ticket.TicketManager
import de.sparkarmy.service.ticket.TicketService
import de.sparkarmy.testDb
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent
import org.junit.jupiter.api.Test

/** Added: which tickets are closed without anybody asking for it. */
class TicketListenerTest {

    private var isActive = true
    private val service = TicketService(testDb())
    private val manager = mockk<TicketManager>(relaxed = true)
    private val features = mockk<FeatureService> { coEvery { isActive(1L, GuildFeature.MOD_TICKET) } answers { isActive } }
    private val listener = TicketListener(service, manager, features, mockk())
    private val guild = mockk<Guild> { every { idLong } returns 1L }

    private suspend fun ticket(options: TicketService.Options, opener: Long = 10L) = service.createTicket(
        service.savePanel(
            TicketService.Panel(
                guildId = 1L, channelId = 2L, mode = TicketMode.THREAD, teamRoleIds = emptySet(),
                title = "a", description = "b", buttonLabel = "c", options = options
            )
        ), opener
    )

    @Test
    fun `closes the tickets of whoever leaves`() = runBlocking<Unit> {
        val options = TicketService.Options(closeOnLeave = true)
        val ticket = ticket(options)
        ticket(TicketService.Options())
        ticket(options, opener = 11L)
        val event = mockk<GuildMemberRemoveEvent> {
            every { this@mockk.guild } returns this@TicketListenerTest.guild
            every { user.idLong } returns 10L
        }
        isActive = false
        listener.onLeave(event)
        coVerify(exactly = 0) { manager.closeAutomatically(any(), any(), any()) }
        isActive = true
        listener.onLeave(event)
        coVerify(exactly = 1) { manager.closeAutomatically(any(), any(), any()) }
        coVerify(exactly = 1) { manager.closeAutomatically(guild, match { it.id == ticket.id }, any()) }
    }

    @Test
    fun `an error does not keep the other tickets from being checked`() = runBlocking<Unit> {
        val options = TicketService.Options(closeAfterDays = 1)
        val first = ticket(options)
        val second = ticket(options)
        coEvery { manager.closeIfInactive(any(), match { it.id == first.id }, any()) } throws IllegalStateException("x")
        coEvery { manager.closeIfInactive(any(), match { it.id == second.id }, any()) } returns true
        listener.closeInactive { guild }
        coVerify(exactly = 1) { manager.askForRating(guild, match { it.id == second.id }, any()) }
    }
}
