package de.sparkarmy.service.honeypot

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.entity.HoneypotConfigEntity
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.honeypot.HoneypotAction
import de.sparkarmy.service.honeypot.HoneypotService.ValidationError
import de.sparkarmy.service.language.Texts
import de.sparkarmy.testDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.EnumSet
import kotlin.time.Duration

/** Added: persistence, guild isolation, caching and validation of honeypot configurations. */
class HoneypotServiceTest {

    private fun dto(guildId: Long = 1L, channelId: Long = 10L) = HoneypotService.ConfigDto(
        guildId, channelId, "content", null, HoneypotAction.BAN, null, null, "reason"
    )

    private suspend fun DBContext.guild(id: Long, honeypot: Boolean = true) = doTransaction {
        Guild.new(id) {
            guildName = "guild $id"
            guildOwner = 1L
            guildFeatures =
                if (honeypot) EnumSet.of(GuildFeature.HONEYPOT) else EnumSet.noneOf(GuildFeature::class.java)
        }
    }

    @Test
    fun `upsert creates a readable config with timestamps and overwrites it`() = runBlocking<Unit> {
        val db = testDb()
        val service = HoneypotService(db)

        assertTrue(service.upsertConfig(dto()))
        assertEquals(dto(), service.getConfig(1L, 10L))
        val created = db.doTransaction { HoneypotConfigEntity.all().single().createdAt }
        assertTrue(created > 0)

        assertTrue(service.upsertConfig(dto().copy(content = "new")))
        db.doTransaction {
            val row = HoneypotConfigEntity.all().single()
            assertEquals("new", row.content)
            assertEquals(created, row.createdAt)
            assertTrue(row.updatedAt >= created)
        }
    }

    @Test
    fun `another guild cannot read, change or delete a config`() = runBlocking<Unit> {
        val service = HoneypotService(testDb())
        service.upsertConfig(dto())

        assertNull(service.getConfig(2L, 10L))
        assertFalse(service.upsertConfig(dto(guildId = 2L)))
        assertFalse(service.updateConfig(dto(guildId = 2L).copy(content = "hijacked")))
        assertFalse(service.setEnabled(2L, 10L, false))
        assertFalse(service.deleteConfig(2L, 10L))
        assertTrue(service.listByGuild(2L).isEmpty())

        assertEquals(dto(), service.getConfig(1L, 10L))
        assertTrue(service.deleteConfig(1L, 10L))
        assertNull(service.getConfig(1L, 10L))
    }

    @Test
    fun `update keeps a disabled config disabled and does not create one`() = runBlocking<Unit> {
        val service = HoneypotService(testDb())
        assertFalse(service.updateConfig(dto()))

        service.upsertConfig(dto())
        service.setEnabled(1L, 10L, false)
        assertTrue(service.updateConfig(dto().copy(content = "new")))

        val stored = service.getConfig(1L, 10L)!!
        assertEquals("new", stored.content)
        assertFalse(stored.enabled)
    }

    /** Added: exempt team roles survive the round trip and reach the listener's cache. */
    @Test
    fun `exempt roles are stored, changed and cleared`() = runBlocking<Unit> {
        val db = testDb()
        db.guild(1L)
        val service = HoneypotService(db)

        service.upsertConfig(dto().copy(exemptRoleIds = setOf(5L, 6L)))
        assertEquals(setOf(5L, 6L), service.getConfig(1L, 10L)!!.exemptRoleIds)
        assertEquals(setOf(5L, 6L), service.findActive(1L, 10L)!!.exemptRoleIds)

        service.updateConfig(dto().copy(exemptRoleIds = setOf(7L)))
        assertEquals(setOf(7L), service.findActive(1L, 10L)!!.exemptRoleIds)

        service.updateConfig(dto())
        assertTrue(service.findActive(1L, 10L)!!.exemptRoleIds.isEmpty())
    }

    @Test
    fun `active cache follows every change`() = runBlocking<Unit> {
        val db = testDb()
        db.guild(1L)
        val service = HoneypotService(db)

        assertNull(service.findActive(1L, 10L))
        service.upsertConfig(dto())
        assertNotNull(service.findActive(1L, 10L))
        assertNull(service.findActive(2L, 10L))
        assertNull(service.findActive(1L, 11L))

        service.updateConfig(dto().copy(content = "new"))
        assertEquals("new", service.findActive(1L, 10L)!!.content)
        service.setEnabled(1L, 10L, false)
        assertNull(service.findActive(1L, 10L))
        service.setEnabled(1L, 10L, true)
        assertNotNull(service.findActive(1L, 10L))
        service.deleteConfig(1L, 10L)
        assertNull(service.findActive(1L, 10L))
    }

    @Test
    fun `feature bit is required and a direct database change expires from the cache`() = runBlocking<Unit> {
        val db = testDb()
        db.guild(1L, honeypot = false)
        val service = HoneypotService(db)
        service.upsertConfig(dto())
        assertNull(service.findActive(1L, 10L))

        db.doTransaction { Guild.findById(1L)!!.guildFeatures = EnumSet.of(GuildFeature.HONEYPOT) }
        // still served from the cache
        assertNull(service.findActive(1L, 10L))

        service.cacheTtl = Duration.ZERO
        assertNotNull(service.findActive(1L, 10L))
    }

    @Test
    fun `validation rejects incomplete or oversized configs`() {
        fun check(expected: ValidationError?, config: HoneypotService.ConfigDto) =
            assertEquals(expected, HoneypotService.validate(config))

        check(null, dto())
        check(ValidationError.ACTION_NOT_ALLOWED, dto().copy(action = HoneypotAction.UNBAN))
        HoneypotService.ROLE_ACTIONS.forEach {
            check(ValidationError.ROLE_REQUIRED, dto().copy(action = it))
            check(null, dto().copy(action = it, roleId = 3L))
        }
        check(ValidationError.ROLE_NOT_ALLOWED, dto().copy(roleId = 3L))
        val timeout = dto().copy(action = HoneypotAction.TIMEOUT)
        check(ValidationError.TIMEOUT_REQUIRED, timeout)
        check(ValidationError.TIMEOUT_OUT_OF_RANGE, timeout.copy(timeoutMinutes = 0))
        check(ValidationError.TIMEOUT_OUT_OF_RANGE, timeout.copy(timeoutMinutes = 40321))
        check(null, timeout.copy(timeoutMinutes = 1))
        check(null, timeout.copy(timeoutMinutes = 40320))
        check(ValidationError.TIMEOUT_NOT_ALLOWED, dto().copy(timeoutMinutes = 5))
        check(null, dto().copy(content = "a".repeat(2000)))
        // Changed: the image does not count as text, but needs a valid address.
        check(null, dto().copy(content = "a".repeat(2000), imageUrl = "https://example.org/a.png"))
        check(ValidationError.MESSAGE_TOO_LONG, dto().copy(content = "a".repeat(2001)))
        listOf("u", "example.org/a.png", "ftp://example.org/a.png", "https://", "https://a b.de/c.png").forEach {
            check(ValidationError.IMAGE_INVALID, dto().copy(imageUrl = it))
        }
        check(ValidationError.REASON_TOO_LONG, dto().copy(reason = "a".repeat(513)))
    }

    /** Added: the message in the channel uses Components v2. */
    @Test
    fun `the message is a container with the text and the optional image`() {
        fun parts(imageUrl: String?) = HoneypotService.message("**Stop**", imageUrl, 12, Texts.of(1L)).let {
            assertTrue(it.isUsingComponentsV2)
            it.components.single().asContainer().components
        }

        // Changed: the counter and its separator follow.
        val withoutImage = parts(null)
        assertEquals("**Stop**", withoutImage.first().asTextDisplay().content)
        assertTrue("12" in withoutImage.last().asTextDisplay().content)
        assertEquals(3, parts(" ").size)
        val (text, image) = parts("https://example.org/a.png")
        assertEquals("**Stop**", text.asTextDisplay().content)
        assertEquals("https://example.org/a.png", image.asMediaGallery().items.single().url)
    }

    /** Added: counter, message and DM. */
    @Test
    fun `hits are counted per honeypot and survive changes of the configuration`() = runBlocking<Unit> {
        val service = HoneypotService(testDb())
        service.upsertConfig(dto())
        service.upsertConfig(dto(channelId = 11L))

        List(20) { async(Dispatchers.Default) { service.recordHit(1L, 10L) } }.awaitAll()
        service.recordHit(2L, 10L)
        service.setMessageId(1L, 10L, 99L)
        service.updateConfig(dto().copy(notifyUser = false, inviteLink = "https://discord.gg/abc"))
        service.upsertConfig(dto().copy(content = "new", notifyUser = false))

        assertEquals(
            dto().copy(content = "new", notifyUser = false, hits = 20, messageId = 99L), service.getConfig(1L, 10L)
        )
        assertEquals(0, service.getConfig(1L, 11L)?.hits)
    }

    @Test
    fun `only invites of Discord are accepted`() {
        fun check(invite: String?) =
            HoneypotService.validate(dto().copy(inviteLink = HoneypotService.normalizeInvite(invite)))

        listOf(null, " ", "discord.gg/abc", "https://discord.gg/abc", "https://discord.com/invite/a-b").forEach {
            assertNull(check(it), it)
        }
        listOf("abc", "https://example.org/abc", "https://discord.gg.example.org/abc", "https://discord.gg/", "http://discord.gg/abc")
            .forEach { assertEquals(ValidationError.INVITE_INVALID, check(it), it) }
    }
}
