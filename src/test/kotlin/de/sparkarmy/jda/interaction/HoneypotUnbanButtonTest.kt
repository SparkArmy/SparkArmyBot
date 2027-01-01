package de.sparkarmy.jda.interaction

import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.punishment.PunishmentExecutor
import de.sparkarmy.service.punishment.PunishmentService
import de.sparkarmy.testDb
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.localization.interaction.LocalizableInteractionHook
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction
import net.dv8tion.jda.api.requests.restaction.interactions.MessageEditCallbackAction
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: who may take back a ban of the catch zone by button, and when. */
class HoneypotUnbanButtonTest {

    private val service = PunishmentService(testDb())
    private val executor = mockk<PunishmentExecutor> { coEvery { forgive(any(), any(), any(), any()) } returns null }
    private val button = HoneypotUnbanButton(service, executor, mockk())

    private val edits = mutableListOf<MessageEditData>()
    private val hook = mockk<LocalizableInteractionHook> {
        every { sendMessage(any<String>()) } returns mockk<WebhookMessageCreateAction<Message>> {
            every { setEphemeral(true) } returns this
            every { submit(true) } returns CompletableFuture.completedFuture(mockk())
        }
        every { editOriginal(capture(edits)) } returns mockk<WebhookMessageEditAction<Message>> {
            every { useComponentsV2() } returns this
            every { useComponentsV2(any()) } returns this
            every { submit(true) } returns CompletableFuture.completedFuture(mockk())
        }
    }

    private fun event(mayBan: Boolean = true) = mockk<ButtonEvent>(relaxed = true).also { event ->
        val edit = mockk<MessageEditCallbackAction> {
            every { submit(true) } returns CompletableFuture.completedFuture(hook)
        }
        every { event.deferEdit() } returns edit
        every { event.hook } returns hook
        every { event.guild!!.idLong } returns 1L
        every { event.member!!.idLong } returns 9L
        every { event.member!!.hasPermission(Permission.BAN_MEMBERS) } returns mayBan
    }

    private suspend fun ban() = service.create(
        PunishmentService.NewPunishment(1L, 20L, null, ModerationAction.BAN, "spam", channelId = 10L)
    ).id.value

    @Test
    fun `a ban is taken back and the button disappears`() = runBlocking<Unit> {
        button.onUnban(event(), ban(), mockk(relaxed = true))

        coVerify(exactly = 1) { executor.forgive(any(), any(), match { it.targetUserId == 20L }, null) }
        val text = edits.single().toData().toString()
        assertTrue("Entbannt von" in text && "<@9>" in text && "<#10>" in text && "spam" in text)
        assertFalse("custom_id" in text)
    }

    @Test
    fun `nothing happens without the permission, or if the ban is over or belongs to another server`() = runBlocking<Unit> {
        val id = ban()
        button.onUnban(event(mayBan = false), id, mockk(relaxed = true))
        button.onUnban(event(), id + 1, mockk(relaxed = true))
        service.markEnded(id)
        button.onUnban(event(), id, mockk(relaxed = true))

        coVerify(exactly = 0) { executor.forgive(any(), any(), any(), any()) }
        verify(exactly = 3) { hook.sendMessage(any<String>()) }
    }
}
