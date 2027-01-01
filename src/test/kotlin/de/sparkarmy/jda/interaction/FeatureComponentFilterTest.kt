package de.sparkarmy.jda.interaction

import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.feature.FeatureService
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.localization.Localization
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: which buttons work while their feature is turned off. */
class FeatureComponentFilterTest {

    private val active = mutableSetOf<GuildFeature>()
    private val service = mockk<FeatureService> { coEvery { isActive(1, any()) } answers { secondArg() in active } }
    private val reply = mockk<ReplyCallbackAction> {
        every { setEphemeral(true) } returns this@mockk
        every { submit(any()) } returns CompletableFuture.completedFuture(null)
    }
    private val event = mockk<ButtonEvent> {
        every { guild } returns mockk { every { idLong } returns 1 }
        every { replyUser(any(), *anyVararg<Localization.Entry>()) } returns reply
    }

    private fun check(handler: String?) = runBlocking { FeatureComponentFilter(service).checkSuspend(event, handler) }

    @Test
    fun `answers instead of the button while its feature is turned off`() {
        for (handler in listOf("Ticket: open", "Feedback: vote for", "ReactionRole: toggle")) assertNotNull(check(handler))
        // Added: the select menu of multi panels.
        assertNotNull(check("Ticket: menu"))
        verify(exactly = 4) { event.replyUser("features.disabled", *anyVararg<Localization.Entry>()) }

        active += listOf(GuildFeature.MOD_TICKET, GuildFeature.FEEDBACK, GuildFeature.REACTIONROLE)
        for (handler in listOf("Ticket: open", "Feedback: vote for", "ReactionRole: toggle")) assertNull(check(handler))
    }

    @Test
    fun `open tickets, appeals, GDPR and temporary buttons always work`() {
        for (handler in listOf("Ticket: claim", "Ticket: close", "Punishment: appeal", "Gdpr: approve", null)) {
            assertEquals(null, check(handler))
        }
    }
}
