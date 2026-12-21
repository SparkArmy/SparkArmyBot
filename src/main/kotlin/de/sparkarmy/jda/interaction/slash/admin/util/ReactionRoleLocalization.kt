package de.sparkarmy.jda.interaction.slash.admin.util

import io.github.freya022.botcommands.api.localization.Localization
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext

object ReactionRoleLocalization {
    fun toggleGuildOnly(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.toggle.guild_only")
    fun toggleMemberNotFound(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.toggle.member_not_found")
    fun toggleNotFound(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.toggle.not_found")
    fun toggleRoleNotFound(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.toggle.role_not_found")
    fun toggleWrongGuild(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.toggle.wrong_guild")
    fun toggleRoleWrongGuild(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.toggle.role_wrong_guild")
    fun toggleRoleRemoved(ctx: AppLocalizationContext, roleName: String) =
        ctx.localizeUser("reactionrole.toggle.role_removed", Localization.Entry("role", roleName))

    fun toggleRoleAdded(ctx: AppLocalizationContext, roleName: String) =
        ctx.localizeUser("reactionrole.toggle.role_added", Localization.Entry("role", roleName))

    fun toggleError(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.toggle.error")

    fun listUnknownRole(ctx: AppLocalizationContext, roleId: Long) =
        ctx.localizeUser("reactionrole.list_unknown_role", Localization.Entry("id", roleId.toString()))

    fun listUnknownChannel(ctx: AppLocalizationContext) = ctx.localizeUser("reactionrole.list_unknown_channel")
}
