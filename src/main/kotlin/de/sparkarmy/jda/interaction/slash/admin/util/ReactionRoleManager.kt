package de.sparkarmy.jda.interaction.slash.admin.util

import de.sparkarmy.database.entity.ReactionRole
import de.sparkarmy.database.entity.ReactionRolePublishedMessage
import de.sparkarmy.database.entity.ReactionRoleTargetChannel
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
import net.dv8tion.jda.api.entities.Message
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.suspendTransaction

private const val STATUS_DRAFT = "DRAFT"

private val logger = KotlinLogging.logger {}

@BService
class ReactionRoleManager(
    private val context: BContext,
    private val buttons: Buttons,
    // Added: everything which only concerns the database moved there, with its bugs fixed.
    private val service: ReactionRoleService
) {

    private companion object {
        const val MAX_BUTTONS_PER_ROW = 5
        const val MAX_ROWS = 5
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
            // Changed: an emptied field clears the value. Blank texts used to be saved, and the form
            // could not be opened again, as fields cannot be filled with them.
            rr.label = label?.trim()?.ifEmpty { null }
            rr.description = description?.trim()?.ifEmpty { null }
            rr.emoji = emoji?.trim()?.ifEmpty { null }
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
        // Changed: other reaction roles in the same channel do not count.
        if (service.isPublished(draftGroupId)) {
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
        // Changed: every draft has its own title and description.
        val container = service.findContainer(guildId, draftGroupId)
        val resolvedTitle = title ?: container?.title
        val resolvedDescription = description ?: container?.description
        val content = buildPublishContent(roles, resolvedTitle, resolvedDescription, localizationContext)
        val actionRows = buildPublishActionRows(roles)

        // Changed: remembers the channel of each message. They used to be matched by position in two
        // differently sorted lists, which mixed them up if there were several channels.
        val createdMessages = linkedMapOf<Long, Long>()

        for (chId in targetChannels) {
            // Changed: a channel which does not work is reported, and does not stop the others.
            try {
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
                )
                    // Added: title and description must not ping @everyone with the permissions of the bot.
                    .setAllowedMentions(emptyList<Message.MentionType>())
                    .await()
                createdMessages[chId] = message.idLong
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to publish reaction role in channel $chId: $e" }
            }
        }

        // Without any message it stays a draft, and can be published again.
        if (createdMessages.isNotEmpty()) {
            service.markPublished(
                draftGroupId,
                createdMessages.map { (channelId, messageId) -> ReactionRoleService.PostedMessage(channelId, messageId) }
            )
        }

        return Pair(createdMessages.values.toList(), targetChannels.filter { it !in createdMessages })
    }

    suspend fun updatePublishedMessages(draftGroupId: String, localizationContext: AppLocalizationContext): List<Long> {
        val roles = getDraftGroup(draftGroupId)
        if (roles.isEmpty()) return emptyList()

        val targetChannels = getTargetChannels(draftGroupId)
        if (targetChannels.isEmpty()) return emptyList()

        val guildId = roles.first().guildId.value

        val container = service.findContainer(guildId, draftGroupId)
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
            // Changed: shortened, role names can be longer than the text of a button.
            val label = (role.buttonText ?: roleName).take(ReactionRoleRules.MAX_LABEL_LENGTH)
            val button = buttons.secondary(label)
                // Changed: invalid emojis saved earlier are left out, Discord rejected the message.
                .withEmoji(ReactionRoleRules.parseEmoji(role.emoji))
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
            // Changed: as above. Blank labels were possible before.
            val label = (role.label?.ifBlank { null } ?: roleName).take(ReactionRoleRules.MAX_LABEL_LENGTH)

            val styleButton = when {
                role.isConfigured == true -> buttons.success(label)
                else -> buttons.secondary(label)
            }
            val withEmoji = styleButton.withEmoji(ReactionRoleRules.parseEmoji(role.emoji))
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
            // Changed: nothing instead of empty lines if they were cleared.
            title?.ifBlank { null }?.let { appendLine(it); appendLine() }
            description?.ifBlank { null }?.let { appendLine(it); appendLine() }
            appendLine(localizationContext.localizeUser("reactionrole.publish_roles_header"))
            roles.forEach { r ->
                val role = context.jda.getRoleById(r.roleId)
                val name = role?.name ?: r.roleId.toString()
                val emojiPart = r.emoji?.takeIf { it.isNotEmpty() }?.let { "$it " }.orEmpty()
                val labelPart = r.label?.takeIf { it.isNotEmpty() }?.let { " — $it" }.orEmpty()
                appendLine("- $emojiPart$name$labelPart")
                // Added: the description could be entered, but was shown nowhere. In one line, as a
                // line break would end the list.
                r.description?.ifBlank { null }?.let { appendLine("  ${it.replace('\n', ' ')}") }
            }
        }.take(Message.MAX_CONTENT_LENGTH_COMPONENT_V2)
    }
}
