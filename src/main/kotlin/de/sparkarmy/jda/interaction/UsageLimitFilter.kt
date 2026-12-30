package de.sparkarmy.jda.interaction

import de.sparkarmy.service.abuse.UsageLimiter
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.application.ApplicationCommandFilter
import io.github.freya022.botcommands.api.commands.application.ApplicationCommandInfo
import io.github.freya022.botcommands.api.components.ComponentInteractionFilter
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.interaction.LocalizableReplyCallback
import io.github.freya022.botcommands.api.localization.interaction.replyUser
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.events.interaction.command.GenericCommandInteractionEvent
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent
import net.dv8tion.jda.api.interactions.Interaction
import net.dv8tion.jda.api.utils.TimeFormat
import java.time.Instant

/**
 * Added: applies [UsageLimiter] to all commands, buttons and select menus. Forms are not counted,
 * as they can only be opened by one of these.
 *
 * The high priority runs it before other filters, which may need the database.
 */
@BService(priority = 100)
class UsageLimitFilter(private val limiter: UsageLimiter) : ApplicationCommandFilter, ComponentInteractionFilter {

    override val global: Boolean get() = true

    override suspend fun checkSuspend(event: GenericCommandInteractionEvent, commandInfo: ApplicationCommandInfo): String? =
        check(event)

    override suspend fun checkSuspend(event: GenericComponentInteractionCreateEvent, handlerName: String?): String? =
        check(event)

    private suspend fun check(event: Interaction): String? {
        // The team does not count for the server, so it can still act during a raid.
        val guildId = event.guild?.idLong?.takeUnless { isTeam(event.member) }
        val wait = limiter.use(event.user.idLong, guildId) ?: return null

        // Rounded up, otherwise the time shown could be too early.
        val until = Instant.now().plus(wait).plusSeconds(1)
        // The events of BotCommands can all answer in the language of the user.
        (event as LocalizableReplyCallback)
            .replyUser("standard.usage_limit", "time" to TimeFormat.RELATIVE.format(until))
            .setEphemeral(true).await()
        return "Usage limit reached"
    }

    private fun isTeam(member: Member?) = member != null && TEAM.any { member.hasPermission(it) }

    private companion object {
        /** Having one of these is enough. */
        val TEAM = listOf(
            Permission.ADMINISTRATOR, Permission.MANAGE_SERVER,
            Permission.BAN_MEMBERS, Permission.KICK_MEMBERS, Permission.MODERATE_MEMBERS
        )
    }
}
