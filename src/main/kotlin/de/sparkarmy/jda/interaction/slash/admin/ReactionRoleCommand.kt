package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleService
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleLocalization
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleManager
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleRules
import de.sparkarmy.jda.interaction.slash.admin.util.parseMessageId
import de.sparkarmy.model.GuildFeature
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.create
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.selections.EntitySelectMenu
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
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
    // Added: finds, lists and deletes published reaction roles.
    private val service: ReactionRoleService,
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

            // Added
            subcommand("delete", ::delete) {
                description = "Deletes a reaction role and its messages, or only one of its roles"
                option("message") { description = "Link or ID of one of its messages" }
                option("role") { description = "Only remove this role and keep the others" }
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
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.permission_denied").queue()
            return
        }

        val modal = modals.create(localizationContext.localizeUser("reactionrole.create_modal_title")) {
            label(localizationContext.localizeUser("reactionrole.create_label_title")) {
                child = TextInput(
                    "title", TextInputStyle.SHORT, isRequired = true,
                    placeholder = localizationContext.localizeUser("reactionrole.create_placeholder_title")
                    // Added: longer texts could not be saved.
                ) { maxLength = ReactionRoleRules.MAX_TITLE_LENGTH }
            }
            label(localizationContext.localizeUser("reactionrole.create_label_description")) {
                child = TextInput(
                    "description", TextInputStyle.PARAGRAPH, isRequired = false,
                    placeholder = localizationContext.localizeUser("reactionrole.create_placeholder_description")
                ) { maxLength = ReactionRoleRules.MAX_DESCRIPTION_LENGTH }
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
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.permission_denied").queue()
            return
        }

        val messageId = message.parseMessageId() ?: run {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.message_id_parse_failed").queue()
            return
        }

        // Changed: found by each of its messages, not only by the first one.
        val group = service.find(event.guild.idLong, messageId) ?: run {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.not_found_combo").queue()
            return
        }

        val guildEntity = transaction {
            Guild.find { Guilds.id eq event.guild.idLong }.firstOrNull()
        } ?: return
        val guildEntityId = guildEntity.id

        val draftGroupId = group.draftGroupId ?: run {
            val newDraftGroupId = UUID.randomUUID().toString()
            for (roleId in group.roleIds) {
                manager.createDraftReactionRole(guildEntityId, newDraftGroupId, roleId)
            }
            newDraftGroupId
        }

        val draftGroup = manager.getDraftGroup(draftGroupId)
        val rows = manager.buildDraftActionRows(draftGroupId, draftGroup, localizationContext)

        val container = service.findContainer(event.guild.idLong, draftGroupId)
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

    /** Added: deletes everything published together with [message], or only [role] of it. */
    suspend fun delete(
        event: GuildSlashEvent,
        message: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        role: Role? = null
    ) {
        if (!event.member.hasPermission(Permission.MANAGE_ROLES)) {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.permission_denied").queue()
            return
        }
        val messageId = message.parseMessageId() ?: run {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.message_id_parse_failed").queue()
            return
        }

        // Deleting several messages may take longer than Discord's 3 second reply window.
        val hook = event.deferReply(true).await()
        val guild = event.guild
        val group = service.find(guild.idLong, messageId)
        val text = when {
            group == null -> localizationContext.localizeUser("reactionrole.not_found_combo")
            role != null && role.idLong !in group.roleIds ->
                localizationContext.localizeUser("reactionrole.role_not_in_message")
            // Without its last role, the message would have no buttons left.
            role != null && group.roleIds.any { it != role.idLong } -> {
                service.deleteRole(group, role.idLong)
                val failed = group.draftGroupId?.let { manager.updatePublishedMessages(it, localizationContext) }
                    ?: group.foreignMessages.map { it.channelId }
                if (failed.isEmpty()) localizationContext.localizeUser("reactionrole.role_deleted")
                else localizationContext.localizeUser(
                    "reactionrole.role_deleted_partial", "channels" to failed.joinToString(", ") { "<#$it>" }
                )
            }
            else -> {
                val left = service.deleteAll(guild, group)
                if (left.isEmpty()) localizationContext.localizeUser("reactionrole.deleted")
                else localizationContext.localizeUser(
                    "reactionrole.deleted_messages_left",
                    "links" to left.joinToString("\n") {
                        "https://discord.com/channels/${guild.id}/${it.channelId}/${it.messageId}"
                    }
                )
            }
        }
        hook.sendMessage(text.take(Message.MAX_CONTENT_LENGTH)).setEphemeral(true).await()
    }

    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        message: String? = null
    ) {
        val guild = event.guild

        if (message != null) {
            val messageId = message.parseMessageId() ?: run {
                event.replyLocalizedEphemeral(localizationContext, "reactionrole.message_id_parse_failed").queue()
                return
            }
            // Changed: both lists read the messages it was really published with.
            reply(event, localizationContext, listOfNotNull(service.find(guild.idLong, messageId)), "reactionrole.list_empty_message")
        } else {
            reply(event, localizationContext, service.list(guild.idLong), "reactionrole.list_empty_guild")
        }
    }

    /** Changed: one function for both lists. Shows the channels with links to the messages, and the roles. */
    private fun reply(
        event: GuildSlashEvent,
        localizationContext: AppLocalizationContext,
        groups: List<ReactionRoleService.Group>,
        emptyKey: String
    ) {
        val lines = groups.map { group ->
            val messages = group.allMessages.joinToString(", ") {
                val channel = event.guild.getGuildChannelById(it.channelId)
                if (channel == null) ReactionRoleLocalization.listUnknownChannel(localizationContext)
                else "[#${channel.name}](https://discord.com/channels/${event.guild.id}/${it.channelId}/${it.messageId})"
            }
            val roles = group.entries.joinToString(", ") {
                val name = event.guild.getRoleById(it.roleId)?.name
                    ?: ReactionRoleLocalization.listUnknownRole(localizationContext, it.roleId)
                listOfNotNull(it.emoji?.ifEmpty { null }, name).joinToString(" ")
            }
            "- $messages: $roles"
        }
        // Whole lines only, as Discord rejects longer messages.
        var length = 0
        val shown = lines.takeWhile { line ->
            length += line.length + 1
            length <= MAX_LIST_LENGTH
        }
        val content = MessageCreate {
            builder.useComponentsV2(true)
            container {
                if (groups.isEmpty()) {
                    text(localizationContext.localizeUser(emptyKey))
                } else {
                    accentColor = Color(129, 63, 203)
                    text(localizationContext.localizeUser("reactionrole.list_reaction_role_message"))
                    separator()
                    text(shown.joinToString("\n") + if (shown.size < lines.size) "\n…" else "")
                }
            }
        }
        event.reply(content).setEphemeral(true).queue()
    }

    private companion object {
        /** Discord allows 4000 characters including the headline. */
        const val MAX_LIST_LENGTH = 3800
    }
}
