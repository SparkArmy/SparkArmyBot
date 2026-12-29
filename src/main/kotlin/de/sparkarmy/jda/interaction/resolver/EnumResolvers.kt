package de.sparkarmy.jda.interaction.resolver

import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.honeypot.HoneypotAction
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

    /** Log channel types for `/logging`. */
    @Resolver
    fun logChannelTypeResolver() = enumResolver<LogChannelType>()
}
