package de.sparkarmy.jda.listener

import de.sparkarmy.coroutines.newCoroutineScope
import de.sparkarmy.coroutines.timer
import de.sparkarmy.jda.interaction.slash.ticket.TicketCommand
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.feature.FeatureService
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.ticket.TicketManager
import de.sparkarmy.service.ticket.TicketService
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.BEventListener.RunMode
import io.github.freya022.botcommands.api.core.events.InjectedJDAEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.events.guild.member.GuildMemberRemoveEvent
import kotlin.time.Duration.Companion.hours

private val logger = KotlinLogging.logger {}

/** Added: closes tickets nobody needs any more, if their panel is set up that way. */
@BService
class TicketListener(
    private val service: TicketService,
    private val ticketManager: TicketManager,
    private val featureService: FeatureService,
    // For the buttons of the rating.
    private val ticketCommand: TicketCommand
) {

    private val scope = newCoroutineScope<TicketListener>()

    /** Fired once, also with several shards. The warnings are stored, so restarts do not matter. */
    @BEventListener
    fun onStart(event: InjectedJDAEvent) {
        val jda = event.jda
        scope.timer(CHECK_INTERVAL) {
            closeInactive { jda.shardManager?.getGuildById(it) ?: jda.getGuildById(it) }
        }
    }

    internal suspend fun closeInactive(findGuild: (Long) -> Guild?) {
        try {
            for ((ticket, panel) in service.findOpenWithTimeLimit()) {
                if (!featureService.isActive(ticket.guildId, GuildFeature.MOD_TICKET)) continue
                // Still loading, or the bot left the server.
                val guild = findGuild(ticket.guildId) ?: continue
                try {
                    if (ticketManager.closeIfInactive(guild, ticket, panel)) {
                        ticketManager.askForRating(guild, ticket, ticketCommand)
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    logger.warn { "Failed to check ticket ${ticket.id} in guild ${ticket.guildId} for inactivity: $e" }
                }
            }
        } catch (e: Exception) {
            // The timer stops for good if this is thrown.
            if (e is CancellationException) throw e
            logger.error(e) { "Failed to look for inactive tickets" }
        }
    }

    @BEventListener(mode = RunMode.ASYNC)
    suspend fun onLeave(event: GuildMemberRemoveEvent) {
        val guild = event.guild
        if (!featureService.isActive(guild.idLong, GuildFeature.MOD_TICKET)) return
        for ((ticket, panel) in service.findOpenByOpener(guild.idLong, event.user.idLong)) {
            if (panel.options.closeOnLeave) {
                ticketManager.closeAutomatically(guild, ticket, Texts.of(guild.idLong)["ticket.reason_left"])
            }
        }
    }

    private companion object {
        val CHECK_INTERVAL = 1.hours
    }
}
