package de.sparkarmy.jda.interaction.resolver

import de.sparkarmy.model.BotActivity
import de.sparkarmy.model.LanguageChoice
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.HoneypotAction
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.model.feedback.FeedbackCategory
import de.sparkarmy.model.notification.NotificationPlatform
import de.sparkarmy.model.ticket.MultiPanelLayout
import de.sparkarmy.model.ticket.TicketColor
import de.sparkarmy.model.ticket.TicketMode
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.core.service.annotations.Resolver
import io.github.freya022.botcommands.api.parameters.enumResolver

/** Resolvers which allow enums as typed slash command options with predefined choices. */
@BService
object EnumResolvers {

    /** Honeypot actions offered to admins; UNBAN is left out since it is meaningless there. */
    @Resolver
    fun honeypotActionResolver() = enumResolver<HoneypotAction>(
        *HoneypotAction.entries.filter { it != HoneypotAction.UNBAN }.toTypedArray()
    )

    /** Added: actions `/punishment forgive` can take back. */
    @Resolver
    fun moderationActionResolver() = enumResolver<ModerationAction>(
        *ModerationAction.entries
            // Changed: a removed timeout cannot be taken back either.
            .filter {
                it != ModerationAction.UNBAN && it != ModerationAction.LOG_ONLY && it != ModerationAction.TIMEOUT_REMOVE
            }
            .toTypedArray()
    ) { nameFunction { it.choiceName } }

    /** Added: private thread or own channel for `/ticket-panel`. */
    @Resolver
    fun ticketModeResolver() = enumResolver<TicketMode>()

    /** Added: how `/ticket-panel multi-create` shows the panels. */
    @Resolver
    fun multiPanelLayoutResolver() = enumResolver<MultiPanelLayout>(*MultiPanelLayout.entries.toTypedArray()) {
        nameFunction { it.displayName }
    }

    /** Added: for `/language`. */
    @Resolver
    fun languageChoiceResolver() = enumResolver<LanguageChoice>(*LanguageChoice.entries.toTypedArray()) {
        nameFunction { it.displayName }
    }

    /** Added: color of the button for `/ticket-settings`. */
    @Resolver
    fun ticketColorResolver() = enumResolver<TicketColor>(*TicketColor.entries.toTypedArray()) {
        nameFunction { it.displayName }
    }

    /** Added: YouTube or Twitch for `/notification`. */
    @Resolver
    fun notificationPlatformResolver() = enumResolver<NotificationPlatform>(*NotificationPlatform.entries.toTypedArray()) {
        nameFunction { it.displayName }
    }

    /** Added: categories for `/feedback`. */
    @Resolver
    fun feedbackCategoryResolver() = enumResolver<FeedbackCategory>(*FeedbackCategory.entries.toTypedArray()) {
        nameFunction { it.displayName }
    }

    /** Added: types for `/bot-status`; UNKNOWN is only the default of the database. */
    @Resolver
    fun botActivityResolver() = enumResolver<BotActivity>(
        *BotActivity.entries.filter { it != BotActivity.UNKNOWN }.toTypedArray()
    ) { nameFunction { it.displayName } }

    /** Log channel types for `/logging`. */
    @Resolver
    fun logChannelTypeResolver() = enumResolver<LogChannelType>()
}
