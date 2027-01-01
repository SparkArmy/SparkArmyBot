package de.sparkarmy.jda.listener

import de.sparkarmy.service.language.Texts
import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.audit.ActionType
import net.dv8tion.jda.api.audit.AuditLogChange
import net.dv8tion.jda.api.audit.AuditLogEntry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Added: translation of audit log entries into messages about the server. */
class ServerLogListenerTest {

    private fun describe(type: ActionType, vararg changes: Triple<String, Any?, Any?>) =
        ServerLogListener.describe(mockk<AuditLogEntry> {
            every { this@mockk.type } returns type
            every { targetIdLong } returns 5L
            every { this@mockk.changes } returns
                changes.associate { (key, old, new) -> key to AuditLogChange(old, new, key) }
        }, Texts.of(1L))

    @Test
    fun `server changes cover name and icon only`() {
        val change = describe(
            ActionType.GUILD_UPDATE, Triple("name", "old", "new"), Triple("icon_hash", "a", "b"), Triple("afk_timeout", 1, 2)
        )
        assertEquals(listOf("name" to "old → new", "icon" to "geändert"), change?.fields)
        assertNull(describe(ActionType.GUILD_UPDATE, Triple("afk_timeout", 1, 2)))
    }

    @Test
    fun `deleted channels are named, as they cannot be mentioned any more`() {
        val change = describe(ActionType.CHANNEL_DELETE, Triple("name", "general", null))
        assertEquals("channel_deleted", change?.title)
        assertEquals(listOf<Pair<String, String?>>("name" to "general"), change?.fields)
    }

    @Test
    fun `role updates show which permissions changed`() {
        val old = Permission.getRaw(Permission.MESSAGE_SEND, Permission.KICK_MEMBERS).toString()
        val new = Permission.getRaw(Permission.MESSAGE_SEND, Permission.BAN_MEMBERS).toString()
        val fields = describe(
            ActionType.ROLE_UPDATE, Triple("permissions", old, new), Triple("hoist", false, true), Triple("color", 0, 1)
        )!!.fields.toMap()

        assertEquals("<@&5>", fields["role"])
        assertEquals("nein → ja", fields["hoist"])
        assertEquals(Permission.BAN_MEMBERS.getName(), fields["permissions_granted"])
        assertEquals(Permission.KICK_MEMBERS.getName(), fields["permissions_revoked"])
        assertEquals("`color`", fields["also_changed"])
    }

    @Test
    fun `other entries are ignored`() {
        assertNull(describe(ActionType.BAN))
        assertNull(describe(ActionType.CHANNEL_UPDATE))
    }
}
