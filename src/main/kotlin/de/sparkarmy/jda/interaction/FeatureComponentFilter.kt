package de.sparkarmy.jda.interaction

import de.sparkarmy.jda.interaction.slash.ticket.TICKET_MENU
import de.sparkarmy.jda.interaction.slash.ticket.TICKET_OPEN
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.feature.FeatureService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.components.ComponentInteractionFilter
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.interaction.LocalizableReplyCallback
import io.github.freya022.botcommands.api.localization.interaction.replyUser
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent

/**
 * Added: blocks the buttons of features which are turned off. Turning a feature off only removes
 * its commands, but the messages with its buttons stay in the channels.
 *
 * What finishes something that already exists keeps working on purpose: the buttons inside open
 * tickets, and appeals, as punishments stay in force. GDPR does not depend on a feature.
 */
@BService
class FeatureComponentFilter(private val service: FeatureService) : ComponentInteractionFilter {

    override val global: Boolean get() = true

    override suspend fun checkSuspend(event: GenericComponentInteractionCreateEvent, handlerName: String?): String? {
        val feature = featureOf(handlerName) ?: return null
        val guildId = event.guild?.idLong ?: return null
        if (service.isActive(guildId, feature)) return null

        // The events of BotCommands can all answer in the language of the user.
        (event as LocalizableReplyCallback).replyUser("features.disabled").setEphemeral(true).await()
        return "Feature $feature is turned off"
    }

    companion object {
        /** The feature a button needs, by the name of its handler, or null if it always works. */
        internal fun featureOf(handlerName: String?): GuildFeature? = when {
            handlerName == null -> null
            // Changed: also the select menu of multi panels.
            handlerName == TICKET_OPEN || handlerName == TICKET_MENU -> GuildFeature.MOD_TICKET
            handlerName.startsWith("Feedback: ") -> GuildFeature.FEEDBACK
            handlerName.startsWith("ReactionRole: ") -> GuildFeature.REACTIONROLE
            else -> null
        }
    }
}
