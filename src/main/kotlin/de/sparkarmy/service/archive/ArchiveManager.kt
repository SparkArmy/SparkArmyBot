package de.sparkarmy.service.archive

import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.archive.ArchiveService.Archived
import de.sparkarmy.service.archive.ArchiveService.SavedOverride
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.ticket.TicketService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.future.asDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.concrete.Category
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.entities.channel.middleman.StandardGuildChannel
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import net.dv8tion.jda.api.managers.channel.attribute.IPermissionContainerManager

private val logger = KotlinLogging.logger {}

/**
 * Added: moves channels to the archive category and back.
 *
 * Archived channels are read-only. Who can see them does not change, so private ones stay private.
 */
@BService
class ArchiveManager(
    private val service: ArchiveService,
    private val ticketService: TicketService,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) {

    /** Why something was not possible, with its localization key. */
    enum class Problem(val key: String) {
        NO_CATEGORY("archive.no_category"),
        CATEGORY_GONE("archive.category_gone"),
        CATEGORY_FULL("archive.category_full"),
        BOT_PERMISSIONS("archive.bot_permissions"),
        ALREADY_ARCHIVED("archive.already_archived"),
        NOT_ARCHIVED("archive.not_archived"),
        OPEN_TICKET("archive.open_ticket"),
        FAILED("archive.failed")
    }

    /** [withoutCategory]: the former category is gone or full, so the channel is in none now. */
    data class RestoreResult(val problem: Problem?, val withoutCategory: Boolean = false)

    // Two admins could archive the same channel at once, the second would save the changed permissions.
    private val mutex = Mutex()

    suspend fun setCategory(guild: Guild, category: Category, userId: Long): Problem? {
        if (!guild.selfMember.hasPermission(category, Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL)) {
            return Problem.BOT_PERMISSIONS
        }
        persistenceService.ensureGuild(guild.idLong)
        service.setCategory(guild.idLong, category.idLong)
        postLog(guild, "archive_category_changed", userId, "category" to name(guild, category))
        return null
    }

    suspend fun archive(guild: Guild, channel: StandardGuildChannel, userId: Long): Problem? = mutex.withLock {
        if (service.find(channel.idLong) != null) return Problem.ALREADY_ARCHIVED
        val categoryId = service.getCategory(guild.idLong) ?: return Problem.NO_CATEGORY
        val category = guild.getCategoryById(categoryId) ?: return Problem.CATEGORY_GONE
        if (category.channels.size >= MAX_CATEGORY_CHANNELS) return Problem.CATEGORY_FULL
        // Its members would lose their permissions in the middle of a conversation.
        if (ticketService.findByChannel(channel.idLong)?.closed == false) return Problem.OPEN_TICKET
        val self = guild.selfMember
        val permitted = self.hasPermission(channel, *CHANNEL_PERMISSIONS) &&
            self.hasPermission(category, Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL)
        if (!permitted) return Problem.BOT_PERMISSIONS
        // Added: threads inherit the permissions of the channel, so their tickets would become read-only too.
        if (hasOpenThreadTicket(guild, channel)) return Problem.OPEN_TICKET

        val everyoneId = guild.idLong
        val current = channel.permissionOverrides.associateBy { it.idLong }
        val former = channel.parentCategory
        // The bot needs an override too: it can only give back what it is allowed to do itself.
        val changed = current.values.filter { it.allowedRaw and WRITE != 0L }.map { it.idLong } + everyoneId + self.idLong
        val saved = changed.distinct().map { id ->
            SavedOverride(id, (current[id]?.allowedRaw ?: 0L) and WRITE, (current[id]?.deniedRaw ?: 0L) and WRITE)
        }

        // Saved first: without it, the channel could not be restored.
        service.save(Archived(guild.idLong, channel.idLong, former?.idLong, saved))
        val problem = attempt(channel) {
            // One request for everything, so it cannot stop halfway.
            val manager = channel.manager
            manager.setParent(category)
            for ([id] in saved) {
                val allow = (current[id]?.allowedRaw ?: 0L) and WRITE.inv()
                val deny = (current[id]?.deniedRaw ?: 0L) and WRITE.inv()
                when (id) {
                    self.idLong -> manager.putMemberPermissionOverride(id, allow or WRITE, deny)
                    everyoneId -> manager.putRolePermissionOverride(id, allow, deny or WRITE)
                    else -> manager.put(id, current.getValue(id).isMemberOverride, allow, (current[id]?.deniedRaw ?: 0L))
                }
            }
            manager.await()
        }
        if (problem != null) {
            service.delete(channel.idLong)
            return problem
        }
        postLog(guild, "channel_archived", userId, "channel" to "<#${channel.idLong}>", "former_category" to name(guild, former))
        null
    }

    /**
     * Added: whether a ticket is open in a thread of [channel]. Threads Discord archived for
     * inactivity count, as their ticket is still open. Deleted ones do not, nobody could close them.
     */
    private suspend fun hasOpenThreadTicket(guild: Guild, channel: StandardGuildChannel): Boolean {
        val threadIds = ticketService.findOpenThreads(channel.idLong).mapNotNull { it.channelId }.toSet()
        if (threadIds.isEmpty() || channel !is TextChannel) return false
        if (threadIds.any { guild.getThreadChannelById(it) != null }) return true
        return try {
            // Archived threads are not cached.
            channel.retrieveArchivedPrivateThreadChannels().takeAsync(MAX_ARCHIVED_THREADS).asDeferred().await()
                .any { it.idLong in threadIds }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Better refuse once too often than lock somebody out of their ticket.
            logger.warn { "Failed to look for open tickets in the threads of channel ${channel.idLong}: $e" }
            true
        }
    }

    /** Only changes the write permissions, others changed since then are kept. */
    suspend fun restore(guild: Guild, channel: StandardGuildChannel, userId: Long): RestoreResult = mutex.withLock {
        val archived = service.find(channel.idLong) ?: return RestoreResult(Problem.NOT_ARCHIVED)
        val self = guild.selfMember
        if (!self.hasPermission(channel, *CHANNEL_PERMISSIONS)) return RestoreResult(Problem.BOT_PERMISSIONS)

        val category = archived.categoryId?.let { guild.getCategoryById(it) }?.takeIf {
            // Also if it was moved back by hand, in which case it is one of those counted.
            (it.channels.size < MAX_CATEGORY_CHANNELS || channel.parentCategoryIdLong == it.idLong) &&
                self.hasPermission(it, Permission.VIEW_CHANNEL, Permission.MANAGE_CHANNEL)
        }
        val current = channel.permissionOverrides.associateBy { it.idLong }
        val problem = attempt(channel) {
            val manager = channel.manager
            manager.setParent(category)
            for ([id, savedAllow, savedDeny] in archived.overrides) {
                // Removed since then, e.g. together with the role.
                val override = current[id] ?: continue
                val allow = (override.allowedRaw and WRITE.inv()) or savedAllow
                val deny = (override.deniedRaw and WRITE.inv()) or savedDeny
                if (allow == 0L && deny == 0L) manager.removePermissionOverride(id)
                else manager.put(id, override.isMemberOverride, allow, deny)
            }
            manager.await()
        }
        if (problem != null) return RestoreResult(problem)
        service.delete(channel.idLong)
        postLog(guild, "channel_restored", userId, "channel" to "<#${channel.idLong}>", "category" to name(guild, category))
        RestoreResult(null, withoutCategory = archived.categoryId != null && category == null)
    }

    private fun IPermissionContainerManager<*, *>.put(id: Long, member: Boolean, allow: Long, deny: Long) {
        if (member) putMemberPermissionOverride(id, allow, deny) else putRolePermissionOverride(id, allow, deny)
    }

    private inline fun attempt(channel: StandardGuildChannel, block: () -> Unit): Problem? = try {
        block()
        null
    } catch (e: InsufficientPermissionException) {
        logger.debug { "Missing permission in channel ${channel.idLong}: $e" }
        Problem.BOT_PERMISSIONS
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        logger.warn { "Failed to move channel ${channel.idLong} of guild ${channel.guild.idLong}: $e" }
        Problem.FAILED
    }

    private fun name(guild: Guild, category: Category?) = category?.let { LogMessages.userText(it.name) } ?: Texts.of(guild.idLong)["log.none"]

    private suspend fun postLog(guild: Guild, title: String, userId: Long, vararg fields: Pair<String, String?>) {
        val channel = loggingService.getActiveChannels(guild.idLong)[LogChannelType.GENERAL]
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return
        logMessageSender.enqueue(listOf(channel), LogMessages.of(guild.idLong).archive(title, userId, *fields))
    }

    companion object {
        /** Limit of Discord. */
        private const val MAX_CATEGORY_CHANNELS = 50
        /** Added: Discord returns 100 per request, newest first. */
        private const val MAX_ARCHIVED_THREADS = 1000

        private val WRITE_PERMISSIONS = listOf(
            Permission.MESSAGE_SEND, Permission.MESSAGE_SEND_IN_THREADS, Permission.CREATE_PUBLIC_THREADS,
            Permission.CREATE_PRIVATE_THREADS, Permission.MESSAGE_ADD_REACTION
        )
        internal val WRITE = Permission.getRaw(WRITE_PERMISSIONS)

        // The bot can only change permissions it has itself.
        private val CHANNEL_PERMISSIONS =
            (WRITE_PERMISSIONS + Permission.VIEW_CHANNEL + Permission.MANAGE_CHANNEL + Permission.MANAGE_PERMISSIONS)
                .toTypedArray()
    }
}
