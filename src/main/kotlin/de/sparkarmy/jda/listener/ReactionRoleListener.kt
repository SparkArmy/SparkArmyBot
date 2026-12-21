package de.sparkarmy.jda.listener

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.database.entity.ReactionRole
import de.sparkarmy.database.entity.ReactionRolePublishedMessage
import de.sparkarmy.database.table.ReactionRolePublishedMessages
import de.sparkarmy.database.table.ReactionRoles
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleLocalization
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleManager
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import dev.freya02.botcommands.jda.ktx.messages.editMessage_
import io.github.freya022.botcommands.api.components.annotations.ComponentData
import io.github.freya022.botcommands.api.components.annotations.JDAButtonListener
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.Handler
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.freya022.botcommands.api.modals.ModalEvent
import io.github.freya022.botcommands.api.modals.Modals
import io.github.freya022.botcommands.api.modals.annotations.ModalData
import io.github.freya022.botcommands.api.modals.annotations.ModalHandler
import io.github.freya022.botcommands.api.modals.annotations.ModalInput
import io.github.freya022.botcommands.api.modals.create
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.textinput.TextInputStyle
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent
import net.dv8tion.jda.api.events.message.MessageBulkDeleteEvent
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import org.jetbrains.exposed.v1.core.eq
import java.util.*

private val logger = KotlinLogging.logger {}

@Handler
@BService
class ReactionRoleListener(
    private val dbContext: DBContext,
    private val manager: ReactionRoleManager,
    private val modals: Modals,
    private val guildCacheView: GuildCacheView
) {

    @ModalHandler("ReactionRole: create")
    suspend fun onCreate(
        event: ModalEvent,
        @ModalInput("title") titleInput: String,
        @ModalInput("description") descriptionInput: String,
        @ModalInput("roles") roleList: List<Role>,
        @ModalInput("channels") channelList: List<String>,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val member = event.member
        if (member == null || !member.hasPermission(Permission.MANAGE_ROLES)) {
            event.replyUser("reactionrole.permission_denied").setEphemeral(true).queue()
            return
        }

        val guild = event.guild ?: run {
            event.replyUser("reactionrole.permission_denied").setEphemeral(true).queue()
            return
        }

        if (roleList.isEmpty()) {
            event.replyUser("reactionrole.role_not_found").setEphemeral(true).queue()
            return
        }

        if (channelList.isEmpty()) {
            event.replyUser("reactionrole.channel_not_found").setEphemeral(true).queue()
            return
        }

        val draftGroupId = UUID.randomUUID().toString()

        val guildEntityId = guildCacheView.save(guild).id
        for (role in roleList) {
            if (guild.getRoleById(role.idLong) == null) continue
            manager.createDraftReactionRole(guildEntityId, draftGroupId, role.idLong)
        }

        manager.saveTargetChannels(draftGroupId, channelList.map { it.toLong() })

        val roles = manager.getDraftGroup(draftGroupId)
        val rows = manager.buildDraftActionRows(draftGroupId, roles, localizationContext)

        val title = titleInput.ifBlank { localizationContext.localizeUser("reactionrole.draft_title_fallback") }
        val description = descriptionInput.takeIf { it.isNotBlank() }

        manager.saveContainer(guildEntityId.value, 0, title, description)

        val content = buildString {
            appendLine(title)
            if (description != null) {
                appendLine(description)
                appendLine()
            }
            appendLine(localizationContext.localizeUser("reactionrole.draft_roles_header"))
            roles.forEach { r ->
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

        event.reply(
            MessageCreate(
                useComponentsV2 = true,
            ) {
                container {
                    text(content)
                    rows.forEach { row ->
                        actionRow(row)
                    }
                }
            }
        ).setEphemeral(true).queue()
    }

    @JDAButtonListener("ReactionRole: toggle")
    suspend fun onButtonClick(
        event: ButtonEvent,
        @ComponentData reactionRoleId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        logger.info { "Received a reaction-role: $reactionRoleId" }

        val hook = event.deferReply().setEphemeral(true).await()
        toggleRole(event, reactionRoleId, hook, localizationContext)
    }

    private suspend fun toggleRole(
        event: ButtonEvent,
        reactionRoleId: Long,
        hook: InteractionHook,
        localizationContext: AppLocalizationContext
    ) {

        logger.info { "Start fun toggleRole" }

        val guild = event.guild ?: run {
            hook.editOriginal(ReactionRoleLocalization.toggleGuildOnly(localizationContext)).queue()
            return
        }
        val member = event.member ?: run {
            hook.editOriginal(ReactionRoleLocalization.toggleMemberNotFound(localizationContext)).queue()
            return
        }

        val reactionRole = dbContext.doTransaction {
            ReactionRole.findById(reactionRoleId)
        } ?: run {
            hook.editOriginal(ReactionRoleLocalization.toggleNotFound(localizationContext)).queue()
            return
        }

        val role = event.jda.getRoleById(reactionRole.roleId) ?: run {
            hook.editOriginal(ReactionRoleLocalization.toggleRoleNotFound(localizationContext)).queue()
            return
        }

        if (reactionRole.guildId.value != guild.idLong) {
            hook.editOriginal(ReactionRoleLocalization.toggleWrongGuild(localizationContext)).queue()
            return
        }

        if (role.guild.idLong != guild.idLong) {
            hook.editOriginal(ReactionRoleLocalization.toggleRoleWrongGuild(localizationContext)).queue()
            return
        }

        val hasRole = member.roles.any { it.idLong == role.idLong }

        try {
            if (hasRole) {
                guild.removeRoleFromMember(member, role).await()
                hook.editOriginal(ReactionRoleLocalization.toggleRoleRemoved(localizationContext, role.name)).queue()
            } else {
                guild.addRoleToMember(member, role).await()
                hook.editOriginal(ReactionRoleLocalization.toggleRoleAdded(localizationContext, role.name)).queue()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to toggle reaction role $reactionRoleId: $e" }
            hook.editOriginal(ReactionRoleLocalization.toggleError(localizationContext)).queue()
        }
    }

    @JDAButtonListener("ReactionRole: configure")
    suspend fun onConfigureButton(
        event: ButtonEvent, @ComponentData reactionRoleId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val rr = dbContext.doTransaction { ReactionRole.findById(reactionRoleId) } ?: return
        if (rr.guildId.value != guild.idLong) return

        event.replyModal(
            modals.create(localizationContext.localizeUser("reactionrole.configure_modal_title")) {
                label(localizationContext.localizeUser("reactionrole.configure_label_label")) {
                    child = TextInput(
                        "label", TextInputStyle.SHORT, isRequired = false,
                        placeholder = rr.label, value = rr.label
                    ) { }
                }
                label(localizationContext.localizeUser("reactionrole.configure_label_description")) {
                    child = TextInput(
                        "description", TextInputStyle.PARAGRAPH, isRequired = false,
                        placeholder = rr.description, value = rr.description
                    ) { }
                }
                label(localizationContext.localizeUser("reactionrole.configure_label_emoji")) {
                    child = TextInput(
                        "emoji", TextInputStyle.SHORT, isRequired = false,
                        placeholder = localizationContext.localizeUser("reactionrole.configure_placeholder_emoji"),
                        value = rr.emoji
                    ) { }
                }
                bindTo("ReactionRole: configure_submit", rr.id.value)
            }
        ).queue()
    }

    @ModalHandler("ReactionRole: configure_submit")
    suspend fun onConfigureSubmit(
        event: ModalEvent,
        @ModalData reactionRoleId: Long,
        @ModalInput("label") label: String?,
        @ModalInput("description") description: String?,
        @ModalInput("emoji") emoji: String?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val rr = dbContext.doTransaction { ReactionRole.findById(reactionRoleId) } ?: return
        if (rr.guildId.value != guild.idLong) return

        manager.configureReactionRole(reactionRoleId, label, description, emoji)

        val draftGroupId = rr.draftGroupId ?: return
        val roles = manager.getDraftGroup(draftGroupId)
        val rows = manager.buildDraftActionRows(draftGroupId, roles, localizationContext)

        val content = buildString {
            appendLine(localizationContext.localizeUser("reactionrole.draft_title_fallback"))
            appendLine(localizationContext.localizeUser("reactionrole.draft_roles_header"))
            roles.forEach { r ->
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

        event.editMessage_ {
            container {
                text(content)
                rows.forEach { row ->
                    actionRow(row)
                }
            }
            builder.useComponentsV2(true)
        }.queue()
    }

    @ModalHandler("ReactionRole: edit_container_submit")
    suspend fun onEditContainerSubmit(
        event: ModalEvent,
        @ModalData draftGroupId: String,
        @ModalInput("title") title: String?,
        @ModalInput("description") description: String?,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val draftGroup = dbContext.doTransaction {
            ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.toList()
        }
        if (draftGroup.isEmpty()) return

        val firstRole = draftGroup.first()
        if (firstRole.guildId.value != guild.idLong) return

        // Save container title/description to dedicated table
        val messageId = firstRole.sourceMessageId
            ?: dbContext.doTransaction {
                draftGroup.mapNotNull { rr ->
                    ReactionRolePublishedMessage.find {
                        ReactionRolePublishedMessages.reactionRoleId.eq(rr.id.value)
                    }.firstOrNull()?.messageId
                }.maxOrNull()
            }
        if (messageId != null) {
            manager.saveContainer(guild.idLong, messageId, title, description)
        }

        event.replyLocalizedEphemeral(localizationContext, "reactionrole.container_saved").queue()
    }

    @JDAButtonListener("ReactionRole: edit_container_modal")
    suspend fun onEditContainerModalButton(
        event: ButtonEvent, @ComponentData draftGroupId: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val draftGroup = dbContext.doTransaction {
            ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.toList()
        }
        if (draftGroup.isEmpty()) return

        val firstRole = draftGroup.first()
        if (firstRole.guildId.value != guild.idLong) return

        val container = manager.findContainerByMessageId(guild.idLong, firstRole.sourceMessageId ?: 0L)

        event.replyModal(
            modals.create(localizationContext.localizeUser("reactionrole.edit_container_modal_title")) {
                label(localizationContext.localizeUser("reactionrole.edit_container_label_title")) {
                    child = TextInput(
                        "title", TextInputStyle.SHORT, isRequired = false,
                        placeholder = localizationContext.localizeUser("reactionrole.edit_container_label_title"),
                        value = container?.title
                    ) { }
                }
                label(localizationContext.localizeUser("reactionrole.edit_container_label_description")) {
                    child = TextInput(
                        "description", TextInputStyle.PARAGRAPH, isRequired = false,
                        placeholder = localizationContext.localizeUser("reactionrole.edit_container_label_description"),
                        value = container?.description
                    ) { }
                }
                bindTo("ReactionRole: edit_container_submit", draftGroupId)
            }
        ).queue()
    }

    @JDAButtonListener("ReactionRole: publish")
    suspend fun onPublishButton(
        event: ButtonEvent, @ComponentData draftGroupId: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val guild = event.guild ?: return
        val roles = dbContext.doTransaction {
            ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.toList()
        }
        if (roles.isEmpty() || roles.any { it.guildId.value != guild.idLong }) return

        val channelCount = manager.getTargetChannels(draftGroupId).size
        val allConfigured = manager.areAllConfigured(draftGroupId)
        if (channelCount == 0) {
            event.replyUser("reactionrole.publish_no_channels").setEphemeral(true).queue()
            return
        }
        if (!allConfigured) {
            event.replyUser("reactionrole.publish_not_configured").setEphemeral(true).queue()
            return
        }

        val container = manager.findContainerByMessageId(guild.idLong, roles.first().sourceMessageId ?: 0L)
        val [_, failedChannelIds] = manager.publishDraft(
            draftGroupId,
            localizationContext,
            container?.title,
            container?.description
        )

        if (failedChannelIds.isNotEmpty()) {
            val failedChannels = failedChannelIds.joinToString(", ") { chId ->
                event.jda.getTextChannelById(chId)?.name ?: chId.toString()
            }
            event.replyLocalizedEphemeral(
                localizationContext, "reactionrole.publish_partial_failure",
                "channels" to failedChannels
            ).queue()
        } else {
            event.editMessage_ {
                container {
                    text(localizationContext.localizeUser("reactionrole.publish_success"))
                }
                builder.useComponentsV2(true)
            }.queue()
        }
    }

    @BEventListener(mode = BEventListener.RunMode.ASYNC)
    suspend fun onMessageDelete(event: MessageDeleteEvent) {
        dbContext.doTransaction {
            val roles = ReactionRole.find { ReactionRoles.messageId eq event.messageIdLong }.toList() +
                    ReactionRole.find { ReactionRoles.sourceMessageId eq event.messageIdLong }.toList()
            val collected = roles.distinctBy { it.id.value }.map { it.id.value.toInt() }
            roles.forEach { it.delete() }
            collected
        }
    }

    @BEventListener(mode = BEventListener.RunMode.ASYNC)
    suspend fun onMessageBulkDelete(event: MessageBulkDeleteEvent) {
        dbContext.doTransaction {
            event.messageIds.forEach { id ->
                val roles = ReactionRole.find { ReactionRoles.messageId eq id.toLong() }.toList() +
                        ReactionRole.find { ReactionRoles.sourceMessageId eq id.toLong() }.toList()
                roles.distinctBy { it.id.value }.forEach { it.delete() }
            }
        }
    }

    @BEventListener(mode = BEventListener.RunMode.ASYNC)
    suspend fun onChannelDelete(event: ChannelDeleteEvent) {
        dbContext.doTransaction {
            val roles = ReactionRole.find { ReactionRoles.channelId eq event.channel.idLong }.toList()
            roles.forEach { it.delete() }
        }
    }
}
