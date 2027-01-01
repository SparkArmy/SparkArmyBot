package de.sparkarmy.service.logging

import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Webhook
import net.dv8tion.jda.api.entities.channel.attribute.IWebhookContainer
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel
import net.dv8tion.jda.api.entities.channel.unions.IThreadContainerUnion
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.RestAction
import net.dv8tion.jda.api.requests.restaction.MessageCreateAction
import net.dv8tion.jda.api.requests.restaction.MessageEditAction
import net.dv8tion.jda.api.requests.restaction.WebhookAction
import net.dv8tion.jda.api.requests.restaction.WebhookMessageCreateAction
import net.dv8tion.jda.api.requests.restaction.WebhookMessageEditAction
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch

/** Added: choice between webhook and bot, webhook lifecycle, fallback channels and the queue. */
class LogMessageSenderTest {

    private val sender = LogMessageSender()
    private val message = LogMessages.of(1L).gdprRequest(1L, 2L, Instant.EPOCH)

    private fun <T> done(value: T): CompletableFuture<T> = CompletableFuture.completedFuture(value)
    private fun <T> failed(error: Throwable): CompletableFuture<T> = CompletableFuture.failedFuture(error)

    private fun discordError(response: ErrorResponse) = mockk<ErrorResponseException>(relaxed = true) {
        every { errorResponse } returns response
    }

    private fun postAction(result: CompletableFuture<Message>) = mockk<WebhookMessageCreateAction<Message>> {
        every { setAllowedMentions(any()) } returns this
        every { setAvatarUrl(any()) } returns this
        every { setThreadId(any<Long>()) } returns this
        every { submit(true) } returns result
    }

    /** A webhook with [owner] whose messages are accepted or fail with [error]. */
    private fun webhook(owner: Long = SELF, error: Throwable? = null): Webhook {
        val action = postAction(if (error == null) done(mockk()) else failed(error))
        return mockk {
            every { token } returns "token"
            every { ownerAsUser?.idLong } returns owner
            every { sendMessage(any<MessageCreateData>()) } returns action
        }
    }

    /** A text channel with [existing] webhooks in which new ones become [created]. */
    private fun channel(
        id: Long = 10L,
        existing: List<Webhook> = emptyList(),
        created: List<Webhook> = emptyList(),
        allowed: Boolean = true,
        botWorks: Boolean = true
    ): TextChannel {
        val list = mockk<RestAction<List<Webhook>>> { every { submit(true) } returns done(existing) }
        val create = mockk<WebhookAction> {
            every { submit(true) } returnsMany
                created.map { done(it) }.ifEmpty { listOf(failed(IllegalStateException("limit"))) }
        }
        val botSend = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns if (botWorks) done(mockk()) else failed(IllegalStateException("cannot send"))
        }
        // IThreadContainerUnion is what JDA returns as the parent of a thread.
        return mockk<TextChannel>(moreInterfaces = arrayOf(IThreadContainerUnion::class)) {
            every { idLong } returns id
            every { jda.selfUser.idLong } returns SELF
            every { jda.selfUser.effectiveAvatarUrl } returns "https://example.org/avatar.png"
            every { guild.idLong } returns 1L
            every { guild.selfMember.hasPermission(any<IWebhookContainer>(), Permission.MANAGE_WEBHOOKS) } returns allowed
            every { retrieveWebhooks() } returns list
            every { createWebhook(any()) } returns create
            every { sendMessage(any<MessageCreateData>()) } returns botSend
        }
    }

    private fun TextChannel.verifyBotPosts(times: Int) =
        verify(exactly = times) { sendMessage(any<MessageCreateData>()) }

    @Test
    fun `the bot's own webhook is reused and looked up only once`() = runBlocking<Unit> {
        val foreign = webhook(owner = 99L)
        val own = webhook()
        val channel = channel(existing = listOf(foreign, own))

        assertSame(channel, sender.send(listOf(channel), message)?.channel)
        sender.send(listOf(channel), message)

        verify(exactly = 2) { own.sendMessage(message) }
        verify(exactly = 0) { foreign.sendMessage(any<MessageCreateData>()) }
        verify(exactly = 1) { channel.retrieveWebhooks() }
        verify(exactly = 0) { channel.createWebhook(any()) }
        channel.verifyBotPosts(0)
    }

    @Test
    fun `concurrent messages create a single webhook`() = runBlocking<Unit> {
        val own = webhook()
        val channel = channel(created = listOf(own))

        List(20) { async(Dispatchers.Default) { sender.send(listOf(channel), message) } }.awaitAll()

        verify(exactly = 1) { channel.createWebhook(LogMessageSender.WEBHOOK_NAME) }
        verify(exactly = 20) { own.sendMessage(message) }
    }

    @Test
    fun `a deleted webhook is replaced once`() = runBlocking<Unit> {
        val deleted = webhook(error = discordError(ErrorResponse.UNKNOWN_WEBHOOK))
        val replacement = webhook()
        val channel = channel(created = listOf(deleted, replacement))

        assertSame(channel, sender.send(listOf(channel), message)?.channel)

        verify(exactly = 1) { deleted.sendMessage(message) }
        verify(exactly = 1) { replacement.sendMessage(message) }
        channel.verifyBotPosts(0)
    }

    @Test
    fun `without the permission the bot posts itself`() = runBlocking<Unit> {
        val channel = channel(allowed = false)

        assertSame(channel, sender.send(listOf(channel), message)?.channel)

        verify(exactly = 0) { channel.retrieveWebhooks() }
        channel.verifyBotPosts(1)
    }

    @Test
    fun `if no webhook can be created the bot posts itself and does not retry at once`() = runBlocking<Unit> {
        val channel = channel()

        sender.send(listOf(channel), message)
        sender.send(listOf(channel), message)

        verify(exactly = 1) { channel.createWebhook(any()) }
        channel.verifyBotPosts(2)
    }

    @Test
    fun `threads are posted to through the webhook of their parent`() = runBlocking<Unit> {
        val own = webhook()
        val parent = channel(existing = listOf(own))
        val thread = mockk<ThreadChannel> {
            every { idLong } returns 11L
            every { parentChannel } returns (parent as IThreadContainerUnion)
        }

        assertSame(thread, sender.send(listOf(thread), message)?.channel)

        verify(exactly = 1) { own.sendMessage(message) }
        // The mock returns the same action for every message.
        val action = own.sendMessage(message)
        verify(exactly = 1) { action.setThreadId(11L) }
    }

    @Test
    fun `the next channel is tried if sending fails, null if all fail`() = runBlocking<Unit> {
        val broken = channel(id = 10L, allowed = false, botWorks = false)
        val working = channel(id = 11L, allowed = false)

        assertSame(working, sender.send(listOf(broken, working), message)?.channel)
        assertNull(sender.send(listOf(broken), message))
    }

    // Added: editing, used to remove buttons.
    @Test
    fun `messages are edited by the webhook, or by the bot if the webhook did not post them`() = runBlocking<Unit> {
        fun webhookEdit(result: CompletableFuture<Message>) = mockk<WebhookMessageEditAction<Message>> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns result
        }
        val botEdit = mockk<MessageEditAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } returns done(mockk())
        }
        val own = webhook()
        val accepted = webhookEdit(done(mockk()))
        val unknown = webhookEdit(failed(discordError(ErrorResponse.UNKNOWN_MESSAGE)))
        every { own.editMessageById(1L, any<MessageEditData>()) } returns accepted
        every { own.editMessageById(2L, any<MessageEditData>()) } returns unknown
        val channel = channel(existing = listOf(own))
        every { channel.editMessageById(any<Long>(), any<MessageEditData>()) } returns botEdit

        assertEquals(true, sender.edit(channel, 1L, message))
        verify(exactly = 0) { channel.editMessageById(any<Long>(), any<MessageEditData>()) }

        assertEquals(true, sender.edit(channel, 2L, message))
        verify(exactly = 1) { channel.editMessageById(2L, any<MessageEditData>()) }
    }

    @Test
    fun `too many waiting messages are dropped and counted`() {
        val started = CountDownLatch(1)
        val blocked = CompletableFuture<Message>()
        val sent = java.util.concurrent.CopyOnWriteArrayList<MessageCreateData>()
        val action = mockk<MessageCreateAction> {
            every { setAllowedMentions(any()) } returns this
            every { submit(true) } answers { started.countDown(); blocked }
        }
        val channel = channel(allowed = false)
        every { channel.sendMessage(capture(sent)) } returns action

        // The first message blocks the worker, so the others have to wait.
        repeat(LogMessageSender.MAX_PENDING + 5) { sender.enqueue(listOf(channel), message) }
        started.await()
        blocked.complete(mockk())

        // All accepted messages plus one notice.
        val expected = LogMessageSender.MAX_PENDING + 1
        verify(timeout = 5000, exactly = expected) { channel.sendMessage(any<MessageCreateData>()) }
        assertEquals(expected, sent.size)
        assertEquals(true, sent.last().components.toString() != message.components.toString())
    }

    @Test
    fun `notifications have their own name and ping only their role`() = runBlocking<Unit> {
        val webhook = webhook()
        val action = webhook.sendMessage(message)
        every { action.setUsername(any()) } returns action
        every { action.mentionRoles(*anyLongVararg()) } returns action
        sender.send(listOf(channel(existing = listOf(webhook))), message, LogMessageSender.Appearance("Twitch", 5L))
        verify { action.setUsername("Twitch") }
        verify { action.setAllowedMentions(emptyList()) }
        verify { action.mentionRoles(5L) }
    }

    private companion object {
        const val SELF = 5L
    }
}
