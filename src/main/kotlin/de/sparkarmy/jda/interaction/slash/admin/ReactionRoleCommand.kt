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
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.create
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.selections.EntitySelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.awt.Color
import java.util.*

@Command
@BService
class ReactionRoleCommand(
    private val manager: ReactionRoleManager,
    private val modals: Modals,
    private val buttons: Buttons,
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

            subcommand("edit", ::edit) {
                option("message") { }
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

    suspend fun edit(
        event: GuildSlashEvent,
        message: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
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

        val roles = manager.findReactionRolesByMessage(event.guild.idLong, messageId)
        if (roles.isEmpty()) {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.not_found_combo")
            return
        }

        val guildEntity = transaction {
            Guild.find { Guilds.id eq event.guild.idLong }.firstOrNull()
        } ?: return
        val guildEntityId = guildEntity.id

        val draftGroupId = roles.first().draftGroupId ?: run {
            val newDraftGroupId = UUID.randomUUID().toString()
            for (role in roles) {
                manager.createDraftReactionRole(guildEntityId, newDraftGroupId, role.roleId)
                val targetChannels = manager.getTargetChannels(role.draftGroupId ?: "")
                if (targetChannels.isNotEmpty()) {
                    manager.saveTargetChannels(newDraftGroupId, targetChannels.toList())
                }
            }
            newDraftGroupId
        }

        val draftGroup = manager.getDraftGroup(draftGroupId)
        val rows = manager.buildDraftActionRows(draftGroupId, draftGroup, localizationContext)

        val container = manager.findContainerByMessageId(event.guild.idLong, messageId)
        val title = container?.title ?: localizationContext.localizeUser("reactionrole.draft_title_fallback")
        val description = container?.description

        val content = buildString {
            appendLine(title)
            if (description != null) {
                appendLine(description)
                appendLine()
            }
            appendLine(localizationContext.localizeUser("reactionrole.draft_roles_header"))
            draftGroup.forEach { r ->
                val roleName = event.jda.getRoleById(r.roleId)?.name ?: ReactionRoleLocalization.listUnknownRole(
                    localizationContext,
                    r.roleId
                )
                val status = if (r.isConfigured) "\u2705" else "\u2755"
                appendLine("- $status $roleName")
            }
            appendLine()
            appendLine(localizationContext.localizeUser("reactionrole.draft_footer"))
        }

        val editContainerButton =
            buttons.secondary(localizationContext.localizeUser("reactionrole.edit_container_button_title")).persistent {
                bindTo("ReactionRole: edit_container_modal", draftGroupId)
            }

        val allRows = mutableListOf<List<net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent>>()
        allRows.addAll(rows)
        if (allRows.isNotEmpty()) {
            allRows.add(listOf(editContainerButton))
        } else {
            allRows.add(listOf(editContainerButton))
        }

        event.reply(
            MessageCreate(
                useComponentsV2 = true,
            ) {
                container {
                    text(content)
                    allRows.forEach { row ->
                        actionRow(row)
                    }
                }
            }
        ).setEphemeral(true).queue()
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
