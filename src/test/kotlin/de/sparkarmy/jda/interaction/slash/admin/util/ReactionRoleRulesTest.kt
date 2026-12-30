package de.sparkarmy.jda.interaction.slash.admin.util

import io.mockk.every
import io.mockk.mockk
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Added: which roles and emojis can be used for a reaction role. */
class ReactionRoleRulesTest {

    private fun role(managed: Boolean = false) = mockk<Role> {
        every { isPublicRole } returns false
        every { isManaged } returns managed
    }

    /** Somebody who is above [below]; the bot is above [belowBot]. */
    private fun member(below: Set<Role>, belowBot: Set<Role>, mayManage: Boolean = true) = mockk<Member> {
        every { hasPermission(Permission.MANAGE_ROLES) } returns mayManage
        every { canInteract(any<Role>()) } answers { firstArg<Role>() in below }
        every { guild.selfMember.canInteract(any<Role>()) } answers { firstArg<Role>() in belowBot }
    }

    @Test
    fun `roles above the member or the bot are forbidden`() {
        val normal = role()
        val admin = role()
        val aboveBot = role()
        val booster = role(managed = true)
        val all = listOf(normal, admin, aboveBot, booster)

        val moderator = member(setOf(normal, aboveBot, booster), setOf(normal, admin, booster))
        assertEquals(listOf(admin, aboveBot, booster), ReactionRoleRules.forbidden(moderator, all))
        assertEquals(emptyList<Role>(), ReactionRoleRules.forbidden(moderator, listOf(normal)))

        val demoted = member(all.toSet(), all.toSet(), mayManage = false)
        assertEquals(all, ReactionRoleRules.forbidden(demoted, all))
    }

    @Test
    fun `only a single emoji is accepted`() {
        // Simple, with variation selector, flag, family, skin tone and keycap.
        listOf("🎮", " 🎮 ", "❤️", "❤", "🇩🇪", "👨‍👩‍👧", "👍🏽", "1️⃣", "🏴󠁧󠁢󠁥󠁮󠁧󠁿").forEach {
            assertNotNull(ReactionRoleRules.parseEmoji(it), it)
        }
        listOf(null, "", " ", "a", "1", "#", "ä", "🎮🎮", "🎮 Spiel", ":smile:", "<:name:123>").forEach {
            assertNull(ReactionRoleRules.parseEmoji(it), it)
        }
    }
}
