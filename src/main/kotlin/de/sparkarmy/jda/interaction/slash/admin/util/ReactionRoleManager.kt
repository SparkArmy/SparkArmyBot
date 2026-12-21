package de.sparkarmy.jda.interaction.slash.admin.util

import de.sparkarmy.database.entity.ReactionRole
import de.sparkarmy.database.entity.ReactionRoleContainer
import de.sparkarmy.database.entity.ReactionRolePublishedMessage
import de.sparkarmy.database.entity.ReactionRoleTargetChannel
import de.sparkarmy.database.table.ReactionRoleContainers
import de.sparkarmy.database.table.ReactionRolePublishedMessages
import de.sparkarmy.database.table.ReactionRoleTargetChannels
import de.sparkarmy.database.table.ReactionRoles
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import dev.freya02.botcommands.jda.ktx.messages.MessageEdit
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.core.BContext
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.components.actionrow.ActionRowChildComponent
import net.dv8tion.jda.api.entities.emoji.Emoji
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction

private const val STATUS_DRAFT = "DRAFT"
private const val STATUS_PUBLISHED = "PUBLISHED"

private val logger = KotlinLogging.logger {}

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

    suspend fun findReactionRolesByMessage(guildId: Long, messageId: Long): List<ReactionRole> {
        return suspendTransaction {
            ReactionRole.find {
                ReactionRoles.guildId eq guildId and
                        (ReactionRoles.messageId.eq(messageId) or ReactionRoles.sourceMessageId.eq(messageId))
            }.toList()
        }
    }

    suspend fun findContainerByMessageId(guildId: Long, messageId: Long): ReactionRoleContainer? {
        return suspendTransaction {
            ReactionRoleContainer.find {
                ReactionRoleContainers.guildId eq guildId and
                        ReactionRoleContainers.messageId.eq(messageId)
            }.firstOrNull()
        }
    }

    suspend fun saveContainer(guildId: Long, messageId: Long, title: String?, description: String?) {
        suspendTransaction {
            val existing = ReactionRoleContainer.find {
                ReactionRoleContainers.guildId eq guildId and
                        ReactionRoleContainers.messageId.eq(messageId)
            }.firstOrNull()
            if (existing != null) {
                existing.title = title
                existing.description = description
            } else {
                ReactionRoleContainer.new {
                    this.guildId = guildId
                    this.messageId = messageId
                    this.title = title
                    this.description = description
                }
            }
        }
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

    suspend fun publishDraft(
        draftGroupId: String,
        localizationContext: AppLocalizationContext,
        title: String? = null,
        description: String? = null
    ): Pair<List<Long>, List<Long>> {
        val roles = getDraftGroup(draftGroupId)
        if (roles.isEmpty()) return Pair(emptyList(), emptyList())

        val targetChannels = getTargetChannels(draftGroupId)
        if (targetChannels.isEmpty()) return Pair(emptyList(), emptyList())

        // Idempotenz: Wenn bereits veröffentlicht, bestehendes Update durchführen statt neue Nachrichten
        val alreadyPublished = roles.any { it.status == STATUS_PUBLISHED }
                || targetChannels.any { chId ->
            suspendTransaction {
                ReactionRolePublishedMessage.find {
                    ReactionRolePublishedMessages.channelId.eq(chId)
                }.firstOrNull() != null
            }
        }

        if (alreadyPublished) {
            val failedChannels = updatePublishedMessages(draftGroupId, localizationContext)
            val messageIds = getTargetChannels(draftGroupId).mapNotNull { chId ->
                suspendTransaction {
                    val roleIds = roles.map { it.id.value }.toSet()
                    ReactionRolePublishedMessage.find {
                        ReactionRolePublishedMessages.channelId.eq(chId)
                    }.map { it.messageId to it.reactionRoleId }
                        .filter { [_, roleId] -> roleId in roleIds }
                        .map { it.first }
                        .maxOrNull()
                }
            }
            return Pair(messageIds, failedChannels)
        }

        val guildId = roles.first().guildId.value
        val firstRole = roles.first()
        val container = firstRole.sourceMessageId?.let { findContainerByMessageId(guildId, it) }
            ?: firstRole.messageId.takeIf { it != 0L }?.let { findContainerByMessageId(guildId, it) }
            ?: findContainerByMessageId(guildId, 0L)
        val resolvedTitle = title ?: container?.title
        val resolvedDescription = description ?: container?.description
        val content = buildPublishContent(roles, resolvedTitle, resolvedDescription, localizationContext)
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
            // Move container from sentinel (0) to first published message ID
            if (firstId != null) {
                val sentinelContainer = ReactionRoleContainer.find {
                    ReactionRoleContainers.guildId eq guildId and
                            ReactionRoleContainers.messageId.eq(0L)
                }.firstOrNull()
                if (sentinelContainer != null) {
                    sentinelContainer.messageId = firstId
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

        return Pair(createdMessageIds, emptyList())
    }

    suspend fun updatePublishedMessages(draftGroupId: String, localizationContext: AppLocalizationContext): List<Long> {
        val roles = getDraftGroup(draftGroupId)
        if (roles.isEmpty()) return emptyList()

        val targetChannels = getTargetChannels(draftGroupId)
        if (targetChannels.isEmpty()) return emptyList()

        val guildId = roles.first().guildId.value

        val sourceMessageId = roles.firstOrNull()?.sourceMessageId
            ?: suspendTransaction {
                val roleIds = roles.map { it.id.value }.toSet()
                ReactionRolePublishedMessage.find {
                    ReactionRolePublishedMessages.channelId.eq(targetChannels.first())
                }.map { it.messageId to it.reactionRoleId }
                    .filter { [_, roleId] -> roleId in roleIds }
                    .map { it.first }
                    .maxOrNull()
            }
        val container = sourceMessageId?.let { findContainerByMessageId(guildId, it) }
        val title = container?.title
        val description = container?.description

        val content = buildPublishContent(roles, title, description, localizationContext)
        val actionRows = buildPublishActionRows(roles)

        val failedChannelIds = mutableListOf<Long>()

        for (chId in targetChannels) {
            val channel = context.jda.getTextChannelById(chId)
            if (channel == null) {
                logger.warn { "Channel $chId not found in JDA cache, skipping update" }
                failedChannelIds.add(chId)
                continue
            }
            val messageId = suspendTransaction {
                val roleIds = roles.map { it.id.value }.toSet()
                ReactionRolePublishedMessage.find {
                    ReactionRolePublishedMessages.channelId.eq(chId)
                }.map { it.messageId to it.reactionRoleId }
                    .filter { [_, roleId] -> roleId in roleIds }
                    .map { it.first }
                    .maxOrNull()
            }

            if (messageId == null) {
                logger.warn { "No published message ID found for channel $chId, skipping update" }
                failedChannelIds.add(chId)
                continue
            }

            try {
                val message = channel.retrieveMessageById(messageId).await()
                message.editMessage(
                    MessageEdit {
                        container {
                            text(content)
                            actionRows.forEach { row ->
                                actionRow(row)
                            }
                        }
                        builder.useComponentsV2(true)
                    }
                ).queue()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to update published message in channel $chId: $e" }
                failedChannelIds.add(chId)
            }
        }

        return failedChannelIds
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
