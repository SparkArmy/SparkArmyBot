package de.sparkarmy.jda.listener

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.database.entity.ReactionRole
import de.sparkarmy.database.table.ReactionRoles
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleLocalization
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleManager
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleRules
import de.sparkarmy.jda.interaction.slash.admin.util.ReactionRoleService
import dev.freya02.botcommands.jda.ktx.components.TextInput
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import dev.freya02.botcommands.jda.ktx.messages.MessageEdit
import dev.freya02.botcommands.jda.ktx.messages.editMessage_
import io.github.freya022.botcommands.api.components.annotations.ComponentData
import io.github.freya022.botcommands.api.components.annotations.JDAButtonListener
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.annotations.BEventListener
import io.github.freya022.botcommands.api.core.annotations.Handler
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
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
import net.dv8tion.jda.api.entities.Member
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.events.channel.ChannelDeleteEvent
import net.dv8tion.jda.api.events.message.MessageBulkDeleteEvent
import net.dv8tion.jda.api.events.message.MessageDeleteEvent
import net.dv8tion.jda.api.interactions.InteractionHook
import net.dv8tion.jda.api.interactions.callbacks.IReplyCallback
import org.jetbrains.exposed.v1.core.eq
import java.util.*
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

@Handler
@BService
class ReactionRoleListener(
    private val dbContext: DBContext,
    private val manager: ReactionRoleManager,
    // Added
    private val service: ReactionRoleService,
    private val modals: Modals,
    private val guildCacheView: GuildCacheView
) {

    // Added: drafts being published, so clicking twice does not post everything twice.
    private val publishing: MutableSet<String> = ConcurrentHashMap.newKeySet()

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

        // Added: checked before anything is saved.
        if (!checkRoles(event, member, roleList, localizationContext)) return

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

        // Changed: per draft, they used to share one entry.
        service.saveContainer(guildEntityId.value, draftGroupId, title, description)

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

    /** Added: answers and returns false if [member] must not offer all of [roles]. */
    private fun checkRoles(
        event: IReplyCallback, member: Member, roles: Collection<Role>, ctx: AppLocalizationContext
    ): Boolean {
        val forbidden = ReactionRoleRules.forbidden(member, roles)
        if (forbidden.isEmpty()) return true
        event.replyLocalizedEphemeral(
            ctx, "reactionrole.role_not_allowed", "roles" to forbidden.joinToString(", ") { it.name }
        ).setAllowedMentions(emptyList<Message.MentionType>()).queue()
        return false
    }

    @JDAButtonListener("ReactionRole: toggle")
    suspend fun onButtonClick(
        event: ButtonEvent,
        @ComponentData reactionRoleId: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        // Changed: only for debugging, this happens with every click.
        logger.debug { "Received a reaction-role: $reactionRoleId" }

        val hook = event.deferReply().setEphemeral(true).await()
        toggleRole(event, reactionRoleId, hook, localizationContext)
    }

    private suspend fun toggleRole(
        event: ButtonEvent,
        reactionRoleId: Long,
        hook: InteractionHook,
        localizationContext: AppLocalizationContext
    ) {

        // Changed: only for debugging, as above.
        logger.debug { "Start fun toggleRole" }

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
                        // Changed: no placeholder, it only repeated the value. The limits keep
                        // Discord and the database from rejecting the text later.
                        value = rr.label?.ifBlank { null }?.take(ReactionRoleRules.MAX_LABEL_LENGTH)
                    ) { maxLength = ReactionRoleRules.MAX_LABEL_LENGTH }
                }
                label(localizationContext.localizeUser("reactionrole.configure_label_description")) {
                    child = TextInput(
                        "description", TextInputStyle.PARAGRAPH, isRequired = false,
                        value = rr.description?.ifBlank { null }?.take(ReactionRoleRules.MAX_ROLE_DESCRIPTION_LENGTH)
                    ) { maxLength = ReactionRoleRules.MAX_ROLE_DESCRIPTION_LENGTH }
                }
                label(localizationContext.localizeUser("reactionrole.configure_label_emoji")) {
                    child = TextInput(
                        "emoji", TextInputStyle.SHORT, isRequired = false,
                        placeholder = localizationContext.localizeUser("reactionrole.configure_placeholder_emoji"),
                        value = rr.emoji?.ifBlank { null }
                    ) { maxLength = ReactionRoleRules.MAX_EMOJI_LENGTH }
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

        // Added: with an invalid emoji, neither the draft nor the published message could be shown.
        if (!emoji.isNullOrBlank() && ReactionRoleRules.parseEmoji(emoji) == null) {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.invalid_emoji").queue()
            return
        }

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

        // Changed: belongs to the draft group, no matter if and where it was published.
        service.saveContainer(guild.idLong, draftGroupId, title, description)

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

        val container = service.findContainer(guild.idLong, draftGroupId)

        event.replyModal(
            modals.create(localizationContext.localizeUser("reactionrole.edit_container_modal_title")) {
                label(localizationContext.localizeUser("reactionrole.edit_container_label_title")) {
                    child = TextInput(
                        "title", TextInputStyle.SHORT, isRequired = false,
                        placeholder = localizationContext.localizeUser("reactionrole.edit_container_label_title"),
                        // Changed: blank values cannot be filled in.
                        value = container?.title?.ifBlank { null }
                    ) { maxLength = ReactionRoleRules.MAX_TITLE_LENGTH }
                }
                label(localizationContext.localizeUser("reactionrole.edit_container_label_description")) {
                    child = TextInput(
                        "description", TextInputStyle.PARAGRAPH, isRequired = false,
                        placeholder = localizationContext.localizeUser("reactionrole.edit_container_label_description"),
                        value = container?.description?.ifBlank { null }
                    ) { maxLength = ReactionRoleRules.MAX_DESCRIPTION_LENGTH }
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

        // Added: checked again, the roles may have been moved since, or somebody else created them.
        val member = event.member ?: return
        if (!checkRoles(event, member, roles.mapNotNull { guild.getRoleById(it.roleId) }, localizationContext)) return

        if (!publishing.add(draftGroupId)) {
            event.replyLocalizedEphemeral(localizationContext, "reactionrole.publish_running").queue()
            return
        }
        try {
            // Added: posting to many channels takes longer than Discord's 3 second reply window.
            event.deferEdit().await()
            publish(event, draftGroupId, localizationContext)
        } finally {
            publishing.remove(draftGroupId)
        }
    }

    /** Changed: own function, answers through the hook as the click was already acknowledged. */
    private suspend fun publish(event: ButtonEvent, draftGroupId: String, localizationContext: AppLocalizationContext) {
        val guild = event.guild ?: return
        val container = service.findContainer(guild.idLong, draftGroupId)

        val [messageIds, failedChannelIds] = manager.publishDraft(
            draftGroupId,
            localizationContext,
            container?.title,
            container?.description
        )

        if (failedChannelIds.isNotEmpty()) {
            val failedChannels = failedChannelIds.joinToString(", ") { chId ->
                event.jda.getTextChannelById(chId)?.name ?: chId.toString()
            }
            // Changed: says so if it was not published at all.
            val key = if (messageIds.isEmpty()) "reactionrole.publish_failed" else "reactionrole.publish_partial_failure"
            event.hook.sendMessage(localizationContext.localizeUser(key, "channels" to failedChannels))
                .setEphemeral(true)
                .await()
        } else {
            event.hook.editOriginal(MessageEdit {
                container {
                    text(localizationContext.localizeUser("reactionrole.publish_success"))
                }
                builder.useComponentsV2(true)
            }).await()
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
