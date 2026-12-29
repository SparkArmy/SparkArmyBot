package de.sparkarmy.jda.listener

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
        })

    @Test
    fun `server changes cover name and icon only`() {
        val change = describe(
            ActionType.GUILD_UPDATE, Triple("name", "old", "new"), Triple("icon_hash", "a", "b"), Triple("afk_timeout", 1, 2)
        )
        assertEquals(listOf("Name" to "old → new", "Icon" to "geändert"), change?.fields)
        assertNull(describe(ActionType.GUILD_UPDATE, Triple("afk_timeout", 1, 2)))
    }

    @Test
    fun `deleted channels are named, as they cannot be mentioned any more`() {
        val change = describe(ActionType.CHANNEL_DELETE, Triple("name", "general", null))
        assertEquals("Kanal gelöscht", change?.title)
        assertEquals(listOf<Pair<String, String?>>("Name" to "general"), change?.fields)
    }

    @Test
    fun `role updates show which permissions changed`() {
        val old = Permission.getRaw(Permission.MESSAGE_SEND, Permission.KICK_MEMBERS).toString()
        val new = Permission.getRaw(Permission.MESSAGE_SEND, Permission.BAN_MEMBERS).toString()
        val fields = describe(
            ActionType.ROLE_UPDATE, Triple("permissions", old, new), Triple("hoist", false, true), Triple("color", 0, 1)
        )!!.fields.toMap()

        assertEquals("<@&5>", fields["Rolle"])
        assertEquals("nein → ja", fields["Getrennt anzeigen"])
        assertEquals(Permission.BAN_MEMBERS.getName(), fields["Rechte vergeben"])
        assertEquals(Permission.KICK_MEMBERS.getName(), fields["Rechte entzogen"])
        assertEquals("`color`", fields["Außerdem geändert"])
    }

    @Test
    fun `other entries are ignored`() {
        assertNull(describe(ActionType.BAN))
        assertNull(describe(ActionType.CHANNEL_UPDATE))
    }
}
