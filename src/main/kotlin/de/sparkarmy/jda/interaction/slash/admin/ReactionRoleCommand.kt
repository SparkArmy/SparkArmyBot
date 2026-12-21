package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleLocalization
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleManager
import de.sparkarmy.jda.interaction.slash.admin.util.parseMessageId
import de.sparkarmy.model.GuildFeature
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.create
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.selections.EntitySelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Role
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.awt.Color

@Command
@BService
class ReactionRoleCommand(
    private val manager: ReactionRoleManager,
    private val modals: Modals
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.REACTIONROLE) != true) return

        manager.ofSubcommands("reactionrole") {

            userPermissions += Permission.MANAGE_CHANNEL

            subcommand("create", ::create) {
                customOption("localizationContext")
            }

            subcommand("delete", ::delete) {
                option("message") { }
                option("role") { }
                customOption("localizationContext")
            }

            subcommand("edit", ::edit) {
                option("message") { }
                option("role") { }
                customOption("localizationContext")
            }

            subcommand("list", ::list) {
                customOption("localizationContext")
                option("message") { }
            }
        }
    }

    fun create(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val member = event.member
        if (!member.hasPermission(Permission.MANAGE_ROLES)) {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.permission_denied")
            return
        }

        val modal = modals.create(localizationContext.localizeUser("reactionrole.create_modal_title")) {
            label(localizationContext.localizeUser("reactionrole.create_label_title")) {
                child = TextInput(
                    "title", TextInputStyle.SHORT, isRequired = true,
                    placeholder = localizationContext.localizeUser("reactionrole.create_placeholder_title")
                ) { }
            }
            label(localizationContext.localizeUser("reactionrole.create_label_description")) {
                child = TextInput(
                    "description", TextInputStyle.PARAGRAPH, isRequired = false,
                    placeholder = localizationContext.localizeUser("reactionrole.create_placeholder_description")
                ) { }
            }
            label(
                localizationContext.localizeUser("reactionrole.create_label_roles"), -1, null,
                EntitySelectMenu.create("roles", EntitySelectMenu.SelectTarget.ROLE)
                    .setRequiredRange(1, 10).build()
            )
            label(
                localizationContext.localizeUser("reactionrole.create_label_channels"), -1, null,
                EntitySelectMenu.create("channels", EntitySelectMenu.SelectTarget.CHANNEL)
                    .setRequiredRange(1, 25).build()
            )
            bindTo("ReactionRole: create")
        }
        event.replyModal(modal).queue()
    }

    suspend fun delete(
        event: GuildSlashEvent,
        message: String,
        role: Role,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val member = event.member
        if (!member.hasPermission(Permission.MANAGE_ROLES)) {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.permission_denied").queue()
            return
        }

        val messageId = message.parseMessageId() ?: run {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.message_id_parse_failed")
            return
        }

        try {
            val deleted = manager.removeReactionRole(event.guild.idLong, messageId, role.idLong)
            if (deleted) {
                event.replyLocalizedEphemeral(localizationContext, "reactionrole.deleted")
            } else {
                event.replyLocalizedEphemeral(localizationContext, "reactionrole.not_found_combo")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.delete_error")
        }
    }

    suspend fun edit(
        event: GuildSlashEvent,
        message: String,
        role: Role,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
    ) {
        val member = event.member
        if (!member.hasPermission(Permission.MANAGE_ROLES)) {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.permission_denied")
            return
        }

        val messageId = message.parseMessageId() ?: run {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.message_id_parse_failed")
            return
        }

        val reactionRole = manager.findReactionRole(event.guild.idLong, messageId, role.idLong) ?: run {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.not_found_combo")
            return
        }

        val modal = modals.create(localizationContext.localizeUser("reactionrole.edit_modal_title")) {
            label(localizationContext.localizeUser("reactionrole.edit_label_label")) {
                child = TextInput(
                    "label", TextInputStyle.SHORT, isRequired = false,
                    placeholder = reactionRole.label, value = reactionRole.label
                ) { }
            }
            label(localizationContext.localizeUser("reactionrole.edit_label_description")) {
                child = TextInput(
                    "description", TextInputStyle.PARAGRAPH, isRequired = false,
                    placeholder = reactionRole.description, value = reactionRole.description
                ) { }
            }
            label(localizationContext.localizeUser("reactionrole.edit_label_emoji")) {
                child = TextInput(
                    "emoji",
                    TextInputStyle.SHORT,
                    isRequired = false,
                    placeholder = localizationContext.localizeUser("reactionrole.edit_placeholder_emoji"),
                    value = reactionRole.emoji
                ) { }
            }
            bindTo("ReactionRole: edit_submit", reactionRole.id.value)
        }
        event.replyModal(modal).queue()
    }

    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        message: String? = null
    ) {
        val guild = event.guild

        if (message != null) {
            val messageId = message.parseMessageId() ?: run {
                event.replyLocalizedEphemeral(localizationContext, "reactionrole.message_id_parse_failed")
                return
            }
            listForMessage(guild.idLong, messageId, event, localizationContext)
        } else {
            listForGuild(guild.idLong, event, localizationContext)
        }
    }

    private suspend fun listForMessage(
        guildId: Long,
        messageId: Long,
        event: GuildSlashEvent,
        localizationContext: AppLocalizationContext
    ) {
        val roles = manager.getReactionRolesForMessage(guildId, messageId)
        val content = if (roles.isEmpty()) {
            MessageCreate {
                container {
                    text(localizationContext.localizeUser("reactionrole.list_empty_message"))
                }
                builder.useComponentsV2(true)
            }
        } else {
            MessageCreate {
                builder.useComponentsV2(true)
                container {
                    accentColor = Color(129, 63, 203)
                    text(localizationContext.localizeUser("reactionrole.list_reaction_role_message"))
                    separator()
                    text(roles.joinToString("\n") { r ->
                        val role =
                            event.jda.getRoleById(r.roleId)
                                ?: return@joinToString ReactionRoleLocalization.listUnknownRole(
                                    localizationContext,
                                    r.roleId
                                )
                        "| ${r.emoji} | ${role.name}"
                    }
                    )
                }
            }
        }
        event.reply(content).setEphemeral(true).queue()
    }

    private suspend fun listForGuild(
        guildId: Long,
        event: GuildSlashEvent,
        localizationContext: AppLocalizationContext
    ) {
        val roles = manager.getReactionRolesForGuild(guildId)
        val content = if (roles.isEmpty()) {
            MessageCreate {
                container {
                    text(localizationContext.localizeUser("reactionrole.list_empty_guild"))
                }
                builder.useComponentsV2(true)
            }
        } else {
            MessageCreate {
                container {
                    accentColor = Color(129, 63, 203)
                    text(localizationContext.localizeUser("reactionrole.list_reaction_role_message"))
                    separator()
                    text(roles.groupBy { it.messageId }
                        .map { (messageId, messageRoles) ->
                            val channel = event.jda.getTextChannelById(messageRoles.first().channelId)
                            val channelName =
                                channel?.name ?: ReactionRoleLocalization.listUnknownChannel(localizationContext)
                            "- Kanal #$channelName (Nachricht $messageId): ${
                                messageRoles.joinToString(", ") { r ->
                                    val role =
                                        event.jda.getRoleById(r.roleId) ?: return@joinToString ReactionRoleLocalization.listUnknownRole(
                                            localizationContext,
                                            r.roleId
                                        )
                                    "${r.emoji} ${role.name}"
                                }
                            }"
                        }
                        .joinToString("\n")
                    )
                }
                builder.useComponentsV2(true)
            }
        }
        event.reply(content).setEphemeral(true).queue()
    }
}
