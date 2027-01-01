package de.sparkarmy.service.honeypot

import de.sparkarmy.model.honeypot.HoneypotAction
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.requests.restaction.MessageEditAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration.Companion.milliseconds

/** Added: posting and changing the message in the honeypot channel. */
class HoneypotMessagesTest {

    private val service = HoneypotService(testDb())
    private val messages = HoneypotMessages(service).also { it.refreshDelay = 300.milliseconds }

    private val edits = mutableListOf<MessageEditData>()
    private var nextId = 100L
    private var editResult: () -> CompletableFuture<Message> = { CompletableFuture.completedFuture(mockk()) }

    private val deletion = mockk<AuditableRestAction<Void>> {
        every { submit(true) } returns CompletableFuture.completedFuture(null)
    }
    private val channel = mockk<TextChannel> {
        every { idLong } returns 10L
        every { sendMessage(any<MessageCreateData>()) } answers {
            val sent = mockk<Message> { every { idLong } returns nextId++ }
            mockk<MessageCreateAction> {
                every { setAllowedMentions(any()) } returns this
                every { submit(true) } returns CompletableFuture.completedFuture(sent)
            }
        }
        every { editMessageById(any<Long>(), capture(edits)) } answers {
            mockk<MessageEditAction> {
                every { setAllowedMentions(any()) } returns this
                every { submit(true) } answers { editResult() }
            }
        }
        every { deleteMessageById(any<Long>()) } returns deletion
    }
    private val guild = mockk<Guild> {
        every { idLong } returns 1L
        every {
            // MockK cannot infer the generic return type on its own.
            hint(GuildMessageChannel::class)
            getChannelById(GuildMessageChannel::class.java, 10L)
        } returns channel
    }

    init {
        every { channel.guild } returns guild
    }

    private suspend fun configure() = service.upsertConfig(
        HoneypotService.ConfigDto(1L, 10L, "content", null, HoneypotAction.BAN, null, null, null)
    )

    @Test
    fun `posting again replaces the former message`() = runBlocking<Unit> {
        configure()
        messages.post(channel)
        assertEquals(100L, service.getConfig(1L, 10L)?.messageId)
        verify(exactly = 0) { deletion.submit(true) }

        messages.post(channel)
        assertEquals(101L, service.getConfig(1L, 10L)?.messageId)
        verify(exactly = 1) { channel.deleteMessageById(100L) }
    }

    @Test
    fun `many hits change the message once, with the final count`() = runBlocking<Unit> {
        configure()
        messages.post(channel)
        repeat(7) {
            service.recordHit(1L, 10L)
            messages.scheduleRefresh(guild, 10L)
        }

        verify(timeout = 5000) { channel.editMessageById(100L, any<MessageEditData>()) }
        // Time for further changes.
        Thread.sleep(500)
        assertTrue("**7**" in edits.single().toData().toString())
    }

    @Test
    fun `a deleted message is forgotten, other errors keep it`() = runBlocking<Unit> {
        configure()
        // Posted before the bot remembered its messages.
        assertFalse(messages.refresh(guild, 10L))
        messages.post(channel)
        assertTrue(messages.refresh(guild, 10L))

        editResult = { CompletableFuture.failedFuture(IllegalStateException("unavailable")) }
        assertFalse(messages.refresh(guild, 10L))
        assertEquals(100L, service.getConfig(1L, 10L)?.messageId)

        val unknown = mockk<ErrorResponseException> { every { errorResponse } returns ErrorResponse.UNKNOWN_MESSAGE }
        editResult = { CompletableFuture.failedFuture(unknown) }
        assertFalse(messages.refresh(guild, 10L))
        assertEquals(null, service.getConfig(1L, 10L)?.messageId)
    }
}
