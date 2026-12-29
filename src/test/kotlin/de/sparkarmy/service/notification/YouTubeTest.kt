package de.sparkarmy.service.notification

import com.sun.net.httpserver.HttpServer
import de.sparkarmy.config.Config
import de.sparkarmy.config.YouTube
import de.sparkarmy.database.entity.YouTubeSubscriptionEntity
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.notification.NotificationPlatform
import de.sparkarmy.testDb
import io.github.freya022.botcommands.api.core.utils.DefaultObjectMapper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.entities.Guild
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Added: subscriptions, messages of the hub and looking up channels. */
class YouTubeTest {

    private val db = testDb()
    private val service = NotificationService(db)
    private val publisher = mockk<NotificationPublisher> { coEvery { publish(any(), any(), any()) } returns true }
    private val hub = YouTubeHub(config(), db, service, publisher)
    private val guild = mockk<Guild>()
    private val client = HttpClient.newHttpClient()

    private fun config(apiKey: String? = null) = Config(
        mockk(), mockk(), YouTube("https://example.org/youtube/", port = 0, apiKey = apiKey)
    )

    private fun feed(videoId: String = VIDEO, published: Instant = Instant.now(), channel: String = CHANNEL) = """
        <feed xmlns:yt="http://www.youtube.com/xml/schemas/2015" xmlns="http://www.w3.org/2005/Atom">
          <title>YouTube video feed</title>
          <entry>
            <yt:videoId>$videoId</yt:videoId>
            <yt:channelId>$channel</yt:channelId>
            <title>Tests &amp; more</title>
            <author><name>New name</name></author>
            <published>$published</published>
          </entry>
        </feed>
    """.trimIndent().toByteArray()

    private fun sign(body: ByteArray, secret: String): String {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(secret.toByteArray(), "HmacSHA1")) }
        return "sha1=" + mac.doFinal(body).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `reads new videos and leaves out deleted ones`() {
        val video = YouTubeFeed.parse(feed(published = Instant.EPOCH)).single()
        assertEquals(YouTubeFeed.Video(VIDEO, CHANNEL, "New name", "Tests & more", Instant.EPOCH), video)
        val deleted = """<feed xmlns:at="http://purl.org/atompub/tombstones/1.0" xmlns="http://www.w3.org/2005/Atom">
            <at:deleted-entry ref="yt:video:$VIDEO" when="2026-01-01T00:00:00+00:00"/></feed>"""
        assertTrue(YouTubeFeed.parse(deleted.toByteArray()).isEmpty())
    }

    @Test
    fun `refuses entities and invalid video ids`() {
        val attack = """<!DOCTYPE feed [<!ENTITY x SYSTEM "file:///etc/passwd">]><feed xmlns="http://www.w3.org/2005/Atom">&x;</feed>"""
        assertThrows(Exception::class.java) { YouTubeFeed.parse(attack.toByteArray()) }
        assertTrue(YouTubeFeed.parse(feed(videoId = "../evil")).isEmpty())
    }

    @Test
    fun `accepts only the right signature`() {
        val body = "body".toByteArray()
        assertTrue(YouTubeFeed.isSigned(body, sign(body, "secret"), "secret"))
        for (wrong in listOf(sign(body, "other"), null, "", "sha1", "md5=00")) {
            assertFalse(YouTubeFeed.isSigned(body, wrong, "secret"))
        }
    }

    @Test
    fun `finds ids and names in what admins type`() {
        assertEquals(CHANNEL, YouTubeFeed.findChannelId("https://www.youtube.com/channel/$CHANNEL/videos"))
        assertNull(YouTubeFeed.findChannelId("@someone"))
        for (input in listOf("@some.one", "some.one", "https://www.youtube.com/@some.one/videos?x=1")) {
            assertEquals("some.one", YouTubeApi.findHandle(input))
        }
        assertNull(YouTubeApi.findHandle("https://example.org/x"))
        assertEquals("someone", TwitchApi.findLogin("https://www.twitch.tv/SomeOne?x=1"))
        assertEquals("someone", TwitchApi.findLogin("@SomeOne"))
        assertNull(TwitchApi.findLogin("https://example.org/someone"))
    }

    @Test
    fun `reads the answer of the YouTube API`() {
        fun read(json: String) = YouTubeApi.read(DefaultObjectMapper.mapper.readTree(json))
        assertEquals(
            YouTubeApi.Result.Found(CHANNEL, "Someone"),
            read("""{"items": [{"id": "$CHANNEL", "snippet": {"title": "Someone"}}]}""")
        )
        assertEquals(YouTubeApi.Result.NotFound, read("""{"pageInfo": {"totalResults": 0}}"""))
    }

    @Test
    fun `names need an API key`() = runBlocking<Unit> {
        assertEquals(YouTubeApi.Result.IdNeeded, YouTubeApi(config()).findChannel("@someone"))
    }

    @Test
    fun `only new videos are posted, on servers with the feature`() = runBlocking<Unit> {
        db.guild()
        db.guild(9L, GuildFeature.LOGGING)
        val wanted = service.save(notification(NotificationPlatform.YOUTUBE, CHANNEL))
        service.save(notification(NotificationPlatform.YOUTUBE, CHANNEL, guildId = 9L))
        fun video(published: Instant) = YouTubeFeed.Video(VIDEO, CHANNEL, "New name", "title", published)

        hub.publish(video(Instant.now().minus(Duration.ofDays(3)))) { guild }
        // Before the notification was created.
        hub.publish(video(Instant.now().minus(Duration.ofHours(2)))) { guild }
        coVerify(exactly = 0) { publisher.publish(any(), any(), any()) }

        hub.publish(video(Instant.now())) { guild }
        coVerify(exactly = 1) { publisher.publish(guild, match { it.id == wanted.id }, match { it.id == VIDEO }) }
        assertEquals("New name", service.find(wanted.id, GUILD)?.sourceName)
    }

    /** From subscribing to the message, with a fake hub and the real server. */
    @Test
    fun `subscribes, confirms and receives signed videos`() = runBlocking<Unit> {
        db.guild()
        service.save(notification(NotificationPlatform.YOUTUBE, CHANNEL))
        val requests = CopyOnWriteArrayList<Map<String, String>>()
        val fakeHub = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fakeHub.createContext("/") { exchange ->
            requests += exchange.requestBody.readAllBytes().decodeToString().split('&').associate {
                val (key, value) = it.split('=')
                key to URLDecoder.decode(value, Charsets.UTF_8)
            }
            exchange.sendResponseHeaders(202, -1)
            exchange.close()
        }
        fakeHub.start()
        try {
            hub.hubUrl = "http://127.0.0.1:${fakeHub.address.port}/"
            val port = hub.start { guild }!!
            hub.updateSubscriptions()
            // Still waiting for the answer, so it does not ask again.
            hub.updateSubscriptions()
            val request = requests.single()
            val callback = request.getValue("hub.callback")
            assertTrue(callback.startsWith("https://example.org/youtube?token="), callback)
            val local = "http://127.0.0.1:$port/youtube?" + callback.substringAfter('?')
            fun get(url: String) =
                client.send(HttpRequest.newBuilder(URI(url)).build(), HttpResponse.BodyHandlers.ofString())
            fun confirm(topic: String) = get(
                "$local&hub.mode=subscribe&hub.challenge=abc&hub.lease_seconds=99999999&hub.topic=" +
                    URLEncoder.encode(topic, Charsets.UTF_8)
            )

            assertEquals(404, get("http://127.0.0.1:$port/youtube?token=wrong&hub.challenge=abc").statusCode())
            assertEquals(404, confirm("https://example.org/other").statusCode())
            val confirmed = confirm(request.getValue("hub.topic"))
            assertEquals(200 to "abc", confirmed.statusCode() to confirmed.body())
            val expires = db.doTransaction { YouTubeSubscriptionEntity.all().single().expiresAt!! }
            assertTrue(expires <= Instant.now().plus(Duration.ofDays(10)).toEpochMilli())

            fun post(body: ByteArray, signature: String) = client.send(
                HttpRequest.newBuilder(URI(local)).header("X-Hub-Signature", signature)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build(),
                HttpResponse.BodyHandlers.discarding()
            ).statusCode()
            val forged = feed(videoId = "forged00000")
            assertEquals(204, post(forged, sign(forged, "guessed")))
            val foreign = feed(videoId = "foreign0000", channel = "UC" + "z".repeat(22))
            assertEquals(204, post(foreign, sign(foreign, request.getValue("hub.secret"))))
            val real = feed()
            assertEquals(204, post(real, sign(real, request.getValue("hub.secret"))))

            coVerify(timeout = 5000, exactly = 1) { publisher.publish(guild, any(), match { it.id == VIDEO }) }
            coVerify(exactly = 0) { publisher.publish(any(), any(), match { it.id != VIDEO }) }
        } finally {
            fakeHub.stop(0)
        }
    }

    @Test
    fun `forgets subscriptions nobody needs`() = runBlocking<Unit> {
        db.guild()
        hub.hubUrl = "http://127.0.0.1:1/"
        val notification = service.save(notification(NotificationPlatform.YOUTUBE, CHANNEL))
        hub.updateSubscriptions()
        assertEquals(1, db.doTransaction { YouTubeSubscriptionEntity.all().count() })
        service.delete(notification.id)
        hub.updateSubscriptions()
        assertEquals(0, db.doTransaction { YouTubeSubscriptionEntity.all().count() })
    }

    private companion object {
        val CHANNEL = "UC" + "a".repeat(22)
        const val VIDEO = "abc-DEF_123"
    }
}
