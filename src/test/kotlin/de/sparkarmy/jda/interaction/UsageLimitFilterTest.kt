package de.sparkarmy.jda.interaction

import de.sparkarmy.service.abuse.UsageLimiter
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.localization.Localization
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.requests.restaction.interactions.ReplyCallbackAction
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: who counts for the limit of the server. */
class UsageLimitFilterTest {

    private val filter = UsageLimitFilter(UsageLimiter())
    private val reply = mockk<ReplyCallbackAction> {
        every { setEphemeral(true) } returns this@mockk
        every { submit(any()) } returns CompletableFuture.completedFuture(null)
    }

    private fun event(userId: Long, vararg permissions: Permission, inGuild: Boolean = true) = mockk<ButtonEvent> {
        every { user.idLong } returns userId
        every { guild } returns if (inGuild) mockk { every { idLong } returns 1 } else null
        every { member } returns if (inGuild) mockk { every { hasPermission(any<Permission>()) } answers { arg<Any>(0).let { it in permissions || (it as? Array<*>)?.any { p -> p in permissions } == true } } } else null
        every { replyUser(any(), *anyVararg<Localization.Entry>()) } returns reply
    }

    private fun check(event: ButtonEvent) = runBlocking { filter.checkSuspend(event, null) }

    @Test
    fun `the team and direct messages work while the server is at its limit`() {
        for (user in 1L..10L) event(user).let { e -> repeat(10) { assertNull(check(e)) } }

        val refused = event(11)
        assertNotNull(check(refused))
        verify(exactly = 1) { refused.replyUser("standard.usage_limit", *anyVararg<Localization.Entry>()) }

        assertNull(check(event(12, Permission.KICK_MEMBERS)))
        assertNull(check(event(13, inGuild = false)))
    }

    @Test
    fun `the team has the limit for each user as well`() {
        val admin = event(1, Permission.ADMINISTRATOR)
        repeat(10) { assertNull(check(admin)) }
        assertNotNull(check(admin))
    }
}
