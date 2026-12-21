package de.sparkarmy.jda.interaction.slash.admin.util

import de.sparkarmy.database.entity.ReactionRole
import de.sparkarmy.database.entity.ReactionRolePublishedMessage
import de.sparkarmy.database.entity.ReactionRoleTargetChannel
import de.sparkarmy.database.table.ReactionRolePublishedMessages
import de.sparkarmy.database.table.ReactionRoleTargetChannels
import de.sparkarmy.database.table.ReactionRoles
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.core.BContext
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.components.actionrow.ActionRow
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.entities.emoji.Emoji
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction

private const val STATUS_DRAFT = "DRAFT"
private const val STATUS_PUBLISHED = "PUBLISHED"

@BService
class ReactionRoleManager(
    private val context: BContext,
    private val buttons: Buttons
) {

    private companion object {
        const val MAX_BUTTONS_PER_ROW = 5
        const val MAX_ROWS = 5
    }

    suspend fun getReactionRolesForMessage(guildId: Long, messageId: Long): List<ReactionRole> {
        return suspendTransaction {
            ReactionRole.find {
                ReactionRoles.guildId.eq(guildId) and
                    ReactionRoles.messageId.eq(messageId)
            }.toList()
        }
    }

    suspend fun getReactionRolesForGuild(guildId: Long): List<ReactionRole> {
        return suspendTransaction {
            ReactionRole.find { ReactionRoles.guildId eq guildId }.toList()
        }
    }

    // ============ Draft / Publish Redesign ============

    suspend fun findReactionRole(guildId: Long, messageId: Long, roleId: Long): ReactionRole? {
        return suspendTransaction {
            ReactionRole.find {
                ReactionRoles.guildId eq guildId and
                        ReactionRoles.roleId.eq(roleId) and
                        ReactionRoles.messageId.eq(messageId)
            }.firstOrNull()
                ?: ReactionRole.find {
                    ReactionRoles.guildId eq guildId and
                            ReactionRoles.roleId.eq(roleId) and
                            ReactionRoles.sourceMessageId.eq(messageId)
                }.firstOrNull()
        }
    }

    suspend fun removeReactionRole(guildId: Long, messageId: Long, roleId: Long): Boolean {
        val result = suspendTransaction {
            val rr = ReactionRole.find {
                ReactionRoles.guildId eq guildId and
                        (ReactionRoles.messageId.eq(messageId) or ReactionRoles.sourceMessageId.eq(messageId)) and
                        ReactionRoles.roleId.eq(roleId)
            }.firstOrNull() ?: return@suspendTransaction null

            val chIds = ReactionRoleTargetChannel.find {
                ReactionRoleTargetChannels.reactionRoleId.eq(rr.id.value)
            }.map { it.channelId }.toSet()

            val msgIds = ReactionRolePublishedMessage.find {
                ReactionRolePublishedMessages.reactionRoleId.eq(rr.id.value)
            }.associateBy { it.channelId }

            Triple(rr, chIds, msgIds)
        } ?: return false

        val [rr, targetChannelIds, publishedMessageIds] = result
        val isPublished = rr.status == STATUS_PUBLISHED
        val buttonId = rr.id.value

        rr.delete()

        // Clean up published message mappings
        suspendTransaction {
            ReactionRolePublishedMessage.find {
                ReactionRolePublishedMessages.reactionRoleId.eq(buttonId)
            }.forEach { it.delete() }
        }

        if (isPublished) {
            for (chId in targetChannelIds) {
                val channel = context.jda.getTextChannelById(chId) ?: continue
                val msgId = publishedMessageIds[chId]?.messageId
                    ?: if (rr.messageId != 0L) rr.messageId else continue
                try {
                    channel.deleteMessageById(msgId).queue()
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                }
            }
        }

        buttons.deleteComponentsByIds(listOf(buttonId.toInt()))
        return true
    }

    suspend fun createDraftReactionRole(guildId: EntityID<Long>, draftGroupId: String, roleId: Long): Long {
        return suspendTransaction {
            val rr = ReactionRole.new {
                this.guildId = guildId
                this.draftGroupId = draftGroupId
                this.roleId = roleId
                this.status = STATUS_DRAFT
                this.isConfigured = false
                this.messageId = 0
                this.channelId = 0
            }
            return@suspendTransaction rr.id.value
        }
    }

    suspend fun configureReactionRole(
        reactionRoleId: Long,
        label: String?,
        description: String?,
        emoji: String?
    ) {
        suspendTransaction {
            val rr = ReactionRole.findById(reactionRoleId) ?: return@suspendTransaction
            if (label != null) rr.label = label
            if (description != null) rr.description = description
            if (emoji != null) rr.emoji = emoji
            rr.isConfigured = true
        }
    }

    suspend fun getDraftGroup(draftGroupId: String): List<ReactionRole> {
        return suspendTransaction {
            ReactionRole.find {
                ReactionRoles.draftGroupId eq draftGroupId
            }.toList()
        }
    }

    suspend fun getTargetChannels(draftGroupId: String): Set<Long> {
        return suspendTransaction {
            val roles = ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.toList()
            val channelIds = mutableSetOf<Long>()
            roles.forEach { role ->
                ReactionRoleTargetChannel.find { ReactionRoleTargetChannels.reactionRoleId.eq(role.id.value) }
                    .map { it.channelId }
                    .forEach { channelIds.add(it) }
            }
            channelIds
        }
    }

    suspend fun areAllConfigured(draftGroupId: String): Boolean {
        return suspendTransaction {
            val roles = ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.toList()
            roles.isNotEmpty() && roles.all { it.isConfigured == true }
        }
    }

    suspend fun saveTargetChannels(draftGroupId: String, channelIds: List<Long>) {
        suspendTransaction {
            val roles = ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.toList()
            roles.forEach { role ->
                ReactionRoleTargetChannel.find { ReactionRoleTargetChannels.reactionRoleId.eq(role.id.value) }
                    .forEach { it.delete() }
                channelIds.forEach { chId ->
                    ReactionRoleTargetChannel.new {
                        this.reactionRoleId = role.id.value
                        this.channelId = chId
                    }
                }
            }
        }
    }

    suspend fun publishDraft(draftGroupId: String, localizationContext: AppLocalizationContext): List<Long> {
        val roles = getDraftGroup(draftGroupId)
        if (roles.isEmpty()) return emptyList()

        val targetChannels = getTargetChannels(draftGroupId)
        if (targetChannels.isEmpty()) return emptyList()

        val firstRole = roles.first()
        val content = buildPublishContent(roles, firstRole.label, firstRole.description, localizationContext)
        val actionRows = buildPublishActionRows(roles)

        val createdMessageIds = mutableListOf<Long>()

        for (chId in targetChannels) {
            val channel = context.jda.getTextChannelById(chId) ?: continue
            val message = channel.sendMessage(
                MessageCreate {
                    builder.useComponentsV2(true)
                    container {
                        text(content)
                        actionRows.forEach { row ->
                            actionRow(row)
                        }
                    }
                }
            ).await() ?: continue
            createdMessageIds.add(message.idLong)
        }

        suspendTransaction {
            val firstId = createdMessageIds.firstOrNull()
            roles.forEach { rr ->
                rr.status = STATUS_PUBLISHED
                if (rr.sourceMessageId == null) {
                    rr.sourceMessageId = firstId
                }
            }
            // Store per-channel published message IDs
            for ([index, chId] in targetChannels.toList().sorted().withIndex()) {
                if (index < createdMessageIds.size) {
                    val msgId = createdMessageIds[index]
                    roles.forEach { rr ->
                        ReactionRolePublishedMessage.find {
                            ReactionRolePublishedMessages.reactionRoleId.eq(rr.id.value) and
                                    ReactionRolePublishedMessages.channelId.eq(chId)
                        }.firstOrNull()?.delete()
                        ReactionRolePublishedMessage.new {
                            this.reactionRoleId = rr.id.value
                            this.channelId = chId
                            this.messageId = msgId
                        }
                    }
                }
            }
        }

        return createdMessageIds
    }

    suspend fun updatePublishedMessages(draftGroupId: String, localizationContext: AppLocalizationContext) {
        val roles = getDraftGroup(draftGroupId)
        if (roles.isEmpty()) return

        val targetChannels = getTargetChannels(draftGroupId)
        if (targetChannels.isEmpty()) return

        val firstRole = roles.first()
        val content = buildPublishContent(roles, firstRole.label, firstRole.description, localizationContext)
        val actionRows = buildPublishActionRows(roles)
        val jdaRows: Array<ActionRow> = actionRows.map { ActionRow.of(it) }.toTypedArray()

        for (chId in targetChannels) {
            val channel = context.jda.getTextChannelById(chId) ?: continue
            val messageId = suspendTransaction {
                val roleIds = roles.map { it.id.value }.toSet()
                ReactionRolePublishedMessage.find {
                    ReactionRolePublishedMessages.channelId.eq(chId)
                }.map { it.messageId to it.reactionRoleId }
                    .filter { [_, roleId] -> roleId in roleIds }.maxOfOrNull { [msgId, _] -> msgId }
            } ?: continue
            try {
                val message = channel.retrieveMessageById(messageId).await()
                message.editMessage(content).setComponents(*jdaRows).queue()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    private suspend fun buildPublishActionRows(
        roles: List<ReactionRole>
    ): List<List<ActionRowChildComponent>> {
        val rows = mutableListOf<List<ActionRowChildComponent>>()
        var currentRow = mutableListOf<ActionRowChildComponent>()

        for (role in roles) {
            if (currentRow.size >= MAX_BUTTONS_PER_ROW) {
                rows.add(currentRow.toList())
                currentRow = mutableListOf()
            }
            if (rows.size >= MAX_ROWS) break

            val roleName = context.jda.getRoleById(role.roleId)?.name ?: role.roleId.toString()
            val label = role.buttonText ?: roleName

            val button = buttons.secondary(label)
                .withEmoji(
                    when {
                        !role.emoji.isNullOrEmpty() -> role.emoji?.let { Emoji.fromUnicode(it) }
                        else -> null
                    }
                )
                .persistent {
                    bindTo("ReactionRole: toggle", role.id.value)
                }
            currentRow.add(button)
        }

        if (currentRow.isNotEmpty() && rows.size < MAX_ROWS) {
            rows.add(currentRow.toList())
        }

        return rows
    }

    suspend fun buildDraftActionRows(
        draftGroupId: String,
        roles: List<ReactionRole>,
        localizationContext: AppLocalizationContext
    ): List<List<ActionRowChildComponent>> {
        val rows = mutableListOf<List<ActionRowChildComponent>>()
        var currentRow = mutableListOf<ActionRowChildComponent>()

        for (role in roles) {
            if (currentRow.size >= MAX_BUTTONS_PER_ROW) {
                rows.add(currentRow.toList())
                currentRow = mutableListOf()
            }
            if (rows.size >= MAX_ROWS) break

            val roleName = context.jda.getRoleById(role.roleId)?.name ?: role.roleId.toString()
            val label = role.label ?: roleName

            val styleButton = when {
                role.isConfigured == true -> buttons.success(label)
                else -> buttons.secondary(label)
            }
            val withEmoji = if (!role.emoji.isNullOrEmpty()) {
                styleButton.withEmoji(Emoji.fromUnicode(role.emoji.orEmpty()))
            } else {
                styleButton
            }
            val button = withEmoji.persistent {
                bindTo("ReactionRole: configure", role.id.value)
            }
            currentRow.add(button)
        }

        if (currentRow.isNotEmpty() && rows.size < MAX_ROWS) {
            rows.add(currentRow.toList())
        }

        val publishButton =
            buttons.primary(localizationContext.localizeUser("reactionrole.draft_button_publish")).persistent {
                bindTo("ReactionRole: publish", draftGroupId)
            }
        if (rows.size >= MAX_ROWS) {
            return rows
        }
        rows.add(listOf(publishButton))

        return rows
    }

    private fun buildPublishContent(
        roles: List<ReactionRole>,
        title: String?,
        description: String?,
        localizationContext: AppLocalizationContext
    ): String {
        return buildString {
            title?.let { appendLine(it); appendLine() }
            description?.let { appendLine(it); appendLine() }
            appendLine(localizationContext.localizeUser("reactionrole.publish_roles_header"))
            roles.forEach { r ->
                val role = context.jda.getRoleById(r.roleId)
                val name = role?.name ?: r.roleId.toString()
                val emojiPart = r.emoji?.takeIf { it.isNotEmpty() }?.let { "$it " }.orEmpty()
                val labelPart = r.label?.takeIf { it.isNotEmpty() }?.let { " — $it" }.orEmpty()
                appendLine("- $emojiPart$name$labelPart")
            }
        }
    }
}
