package de.sparkarmy.jda.interaction.slash.admin.util

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.ReactionRole
import de.sparkarmy.database.entity.ReactionRoleContainer
import de.sparkarmy.database.entity.ReactionRolePublishedMessage
import de.sparkarmy.database.entity.ReactionRoleTargetChannel
import de.sparkarmy.database.table.ReactionRoleContainers
import de.sparkarmy.database.table.ReactionRolePublishedMessages
import de.sparkarmy.database.table.ReactionRoleTargetChannels
import de.sparkarmy.database.table.ReactionRoles
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.requests.ErrorResponse
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.or

internal const val STATUS_PUBLISHED = "PUBLISHED"

private val logger = KotlinLogging.logger {}

/**
 * Added: finds, lists and deletes published reaction roles, and stores their titles. Separate from
 * [ReactionRoleManager], which needs the framework and therefore cannot be tested.
 */
@BService
class ReactionRoleService(private val dbContext: DBContext) {

    data class PostedMessage(val channelId: Long, val messageId: Long)

    /** One role which can be picked. */
    data class Entry(val id: Long, val roleId: Long, val emoji: String?)

    /** Everything which was published together. */
    data class Group(
        val draftGroupId: String?,
        val entries: List<Entry>,
        /** Messages of the bot, one per channel. */
        val messages: Set<PostedMessage>,
        /** From before the bot posted them itself, these can belong to somebody else. */
        val foreignMessages: Set<PostedMessage>,
        val sourceMessageId: Long?
    ) {
        val roleIds: List<Long> get() = entries.map { it.roleId }
        val allMessages: Set<PostedMessage> get() = messages + foreignMessages
    }

    /** Finds a reaction role by any of its messages, not only by the first one. */
    suspend fun find(guildId: Long, messageId: Long): Group? = dbContext.doTransaction {
        // 0 stands for "not published".
        if (messageId == 0L) return@doTransaction null
        val published = ReactionRolePublishedMessage
            .find { ReactionRolePublishedMessages.messageId eq messageId }
            // One by one, as Exposed cannot use inList with the id columns of this project.
            .mapNotNull { ReactionRole.findById(it.reactionRoleId) }
            .filter { it.guildId.value == guildId }
        val found = published + ReactionRole.find {
            (ReactionRoles.guildId eq guildId) and
                ((ReactionRoles.messageId eq messageId) or (ReactionRoles.sourceMessageId eq messageId))
        }
        if (found.isEmpty()) return@doTransaction null

        val draftGroupId = found.firstNotNullOfOrNull { it.draftGroupId }
        val all = if (draftGroupId == null) found.distinctBy { it.id } else ReactionRole.find {
            (ReactionRoles.guildId eq guildId) and (ReactionRoles.draftGroupId eq draftGroupId)
        }.toList()
        toGroup(all)
    }

    /** All published reaction roles of a server; drafts are left out. */
    suspend fun list(guildId: Long): List<Group> = dbContext.doTransaction {
        ReactionRole.find { ReactionRoles.guildId eq guildId }
            // Those from before there were groups are kept together by their message.
            .groupBy { it.draftGroupId ?: "message ${it.messageId}" }
            .map { (_, rows) -> toGroup(rows) }
            .filter { it.allMessages.isNotEmpty() }
    }

    private fun toGroup(all: List<ReactionRole>): Group {
        val ids = all.map { it.id.value }
        return Group(
            draftGroupId = all.firstNotNullOfOrNull { it.draftGroupId },
            entries = all.map { Entry(it.id.value, it.roleId, it.emoji) },
            messages = ReactionRolePublishedMessage
                .find { ReactionRolePublishedMessages.reactionRoleId inList ids }
                .mapTo(linkedSetOf()) { PostedMessage(it.channelId, it.messageId) },
            foreignMessages = all.filter { it.messageId != 0L }
                .mapTo(linkedSetOf()) { PostedMessage(it.channelId, it.messageId) },
            sourceMessageId = all.firstNotNullOfOrNull { it.sourceMessageId }
        )
    }

    /**
     * If anything of this draft group was published before. Used to look for any message in the same
     * channels, so a second reaction role could not be published there.
     */
    suspend fun isPublished(draftGroupId: String): Boolean = dbContext.doTransaction {
        ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.any { row ->
            row.status == STATUS_PUBLISHED ||
                !ReactionRolePublishedMessage.find { ReactionRolePublishedMessages.reactionRoleId eq row.id.value }.empty()
        }
    }

    /** Remembers where a draft group was published. */
    suspend fun markPublished(draftGroupId: String, messages: List<PostedMessage>) = dbContext.doTransaction {
        ReactionRole.find { ReactionRoles.draftGroupId eq draftGroupId }.toList().forEach { row ->
            row.status = STATUS_PUBLISHED
            if (row.sourceMessageId == null) row.sourceMessageId = messages.firstOrNull()?.messageId
            messages.forEach {
                ReactionRolePublishedMessage.new {
                    reactionRoleId = row.id.value
                    channelId = it.channelId
                    messageId = it.messageId
                }
            }
        }
    }

    /** Title and description of a draft group, published or not. */
    suspend fun findContainer(guildId: Long, draftGroupId: String): ReactionRoleContainer? =
        dbContext.doTransaction { containerRow(guildId, draftGroupId) }

    suspend fun saveContainer(guildId: Long, draftGroupId: String, title: String?, description: String?) {
        dbContext.doTransaction {
            val row = containerRow(guildId, draftGroupId) ?: ReactionRoleContainer.new {
                this.guildId = guildId
                this.draftGroupId = draftGroupId
            }
            row.title = title
            row.description = description
        }
    }

    private fun containerRow(guildId: Long, draftGroupId: String): ReactionRoleContainer? = ReactionRoleContainer.find {
        (ReactionRoleContainers.guildId eq guildId) and (ReactionRoleContainers.draftGroupId eq draftGroupId)
    }.firstOrNull()

    /** Removes one role from [group]; its messages have to be updated afterwards. */
    suspend fun deleteRole(group: Group, roleId: Long) =
        deleteEntries(group.entries.filter { it.roleId == roleId }.map { it.id })

    /**
     * Deletes [group] and its messages. Members keep the roles.
     *
     * @return messages which are still there and whose buttons do not work any more
     */
    suspend fun deleteAll(guild: Guild, group: Group): Set<PostedMessage> {
        // First, as the listener for deleted messages would remove the entries at the same time.
        deleteEntries(group.entries.map { it.id })
        dbContext.doTransaction {
            val messageIds = group.messages.map { it.messageId } + listOfNotNull(group.sourceMessageId)
            ReactionRoleContainer.find {
                (ReactionRoleContainers.guildId eq guild.idLong) and (ReactionRoleContainers.messageId inList messageIds)
            }.forEach { it.delete() }
            // Without a group, comparing with null would match entries of others.
            group.draftGroupId?.let { containerRow(guild.idLong, it) }?.delete()
        }

        val channelIds = group.messages.map { it.channelId }
        val left = group.messages.filterNot { deleteMessage(guild, it, channelIds) }
        return (left + group.foreignMessages).toSet()
    }

    private suspend fun deleteEntries(ids: List<Long>) = dbContext.doTransaction {
        ReactionRolePublishedMessage.find { ReactionRolePublishedMessages.reactionRoleId inList ids }.forEach { it.delete() }
        ReactionRoleTargetChannel.find { ReactionRoleTargetChannels.reactionRoleId inList ids }.forEach { it.delete() }
        ids.forEach { ReactionRole.findById(it)?.delete() }
    }

    /**
     * Returns false if the message may still exist. Older entries can name the wrong one of
     * [channelIds], so the others are tried as well.
     */
    private suspend fun deleteMessage(guild: Guild, message: PostedMessage, channelIds: List<Long>): Boolean {
        var gone = true
        for (channelId in (listOf(message.channelId) + channelIds).distinct()) {
            // A deleted channel took its messages along.
            val channel = guild.getTextChannelById(channelId) ?: continue
            try {
                channel.deleteMessageById(message.messageId).await()
                return true
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if ((e as? ErrorResponseException)?.errorResponse == ErrorResponse.UNKNOWN_MESSAGE) continue
                logger.warn { "Failed to delete reaction role message ${message.messageId} in channel $channelId: $e" }
                gone = false
            }
        }
        return gone
    }
}
