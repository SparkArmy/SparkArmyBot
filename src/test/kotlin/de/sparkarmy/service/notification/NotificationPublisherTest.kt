package de.sparkarmy.service.notification

import de.sparkarmy.model.notification.NotificationPlatform
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.testDb
import de.sparkarmy.service.language.Texts
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/** Added: posting once, and following streams until they end. */
class NotificationPublisherTest {

    private val db = testDb()
    private val service = NotificationService(db)
    private val channel = mockk<TextChannel> { every { idLong } returns TARGET }
    private val guild = mockk<Guild> {
        every { hint(GuildMessageChannel::class); getChannelById(GuildMessageChannel::class.java, TARGET) } returns channel
    }
    private val sent = LogMessageSender.Sent(channel, mockk<Message> { every { idLong } returns MESSAGE })
    private val sender = mockk<LogMessageSender> {
        coEvery { send(any(), any(), any()) } returns sent
        coEvery { edit(any(), any(), any()) } returns true
    }
    private val publisher = NotificationPublisher(service, sender)
    private val twitch = mockk<TwitchApi> { every { isConfigured } returns true }
    private val watcher = TwitchWatcher(service, publisher, twitch)

    private fun live(id: String?) {
        coEvery { twitch.findLive(any()) } returns if (id == null) emptyMap() else mapOf(
            "77" to TwitchApi.LiveStream(id, "77", "someone", "Someone", "title", "game", Instant.now().minusSeconds(600))
        )
    }

    private suspend fun check() = watcher.check { guild }
    private fun posted(times: Int) = coVerify(exactly = times) { sender.send(any(), any(), any()) }
    private fun edited(times: Int) = coVerify(exactly = times) { sender.edit(channel, MESSAGE, any()) }

    @Test
    fun `the same video is posted once, also at the same time`() = runBlocking<Unit> {
        val notification = service.save(notification(NotificationPlatform.YOUTUBE, "x").copy(roleId = 5L))
        val content = Content("video", "title", "https://example.org/v", "https://example.org/i.jpg", Instant.now())
        val results = List(5) { async { publisher.publish(guild, notification, content) } }.awaitAll()
        assertEquals(1, results.count { it })
        coVerify(exactly = 1) { sender.send(listOf(channel), any(), match { it.pingRoleId == 5L && it.username == "YouTube" }) }
    }

    @Test
    fun `a video which could not be posted can be tried again`() = runBlocking<Unit> {
        val notification = service.save(notification(NotificationPlatform.YOUTUBE, "x"))
        val content = Content("video", "title", "https://example.org/v", "https://example.org/i.jpg", Instant.now())
        coEvery { sender.send(any(), any(), any()) } returns null
        assertFalse(publisher.publish(guild, notification, content))
        coEvery { sender.send(any(), any(), any()) } returns sent
        assertTrue(publisher.publish(guild, notification, content))
    }

    @Test
    fun `a stream is posted once and changed after it ended`() = runBlocking<Unit> {
        db.guild()
        service.save(notification(NotificationPlatform.TWITCH, "77"))
        live("s1")
        check()
        check()
        posted(1)

        // Missing for a moment.
        live(null)
        check()
        check()
        live("s1")
        check()
        live(null)
        check()
        check()
        edited(0)
        check()
        check()
        edited(1)

        live("s2")
        check()
        posted(2)
    }

    @Test
    fun `an error of Twitch does not end streams`() = runBlocking<Unit> {
        db.guild()
        service.save(notification(NotificationPlatform.TWITCH, "77"))
        live("s1")
        check()
        coEvery { twitch.findLive(any()) } throws IllegalStateException("down")
        repeat(5) { assertTrue(runCatching { check() }.isFailure) }
        edited(0)
        assertEquals(1, service.findOpenStreams().size)
    }

    @Test
    fun `placeholders are filled once and names have no formatting`() {
        val text = NotificationMessages.published(
            notification(NotificationPlatform.YOUTUBE, "x").copy(sourceName = "a_b_", text = "{name}: {title} {link}", roleId = 5L),
            Content("v", "about {link}", "https://example.org/v", "https://example.org/i.jpg", Instant.now()),
            Texts.of(1L)
        ).toData().toString()
        assertTrue("<@&5> " in text, text)
        assertTrue("about {link} https://example.org/v" in text, text)
        assertFalse("a_b_" in text, text)
    }

    private companion object {
        const val MESSAGE = 50L
    }
}
