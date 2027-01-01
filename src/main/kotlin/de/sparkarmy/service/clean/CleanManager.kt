package de.sparkarmy.service.clean

import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.clean.CleanService.Schedule
import de.sparkarmy.service.feature.FeatureService
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.logging.MessageCache
import de.sparkarmy.service.persistence.PersistenceService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.buttons.Button
import net.dv8tion.jda.api.components.selections.SelectMenu
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.utils.TimeUtil
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * Added: deletes many messages at once, on command or regularly.
 *
 * Pinned messages stay, and so do those of the bot with buttons or menus, e.g. ticket panels.
 */
@BService
class CleanManager(
    private val service: CleanService,
    private val featureService: FeatureService,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender,
    private val messageCache: MessageCache
) {

    /** Why something was not possible, with its localization key. */
    enum class Problem(val key: String) {
        BOT_PERMISSIONS("clean.bot_permissions"),
        ALREADY_RUNNING("clean.already_running"),
        PROTECTED("clean.protected"),
        TOO_MANY("clean.too_many_schedules"),
        /** Some messages may have been deleted before. */
        FAILED("clean.failed")
    }

    /** [complete] is false if there are more messages than one run may delete. */
    data class Result(val problem: Problem?, val deleted: Int = 0, val complete: Boolean = true)

    internal var now: () -> Instant = Instant::now

    // Two runs in one channel would try to delete the same messages.
    private val running: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    // What the runs of a large channel deleted so far, to log it once. Only in memory, a restart may lose it.
    private val unfinished = ConcurrentHashMap<Long, Int>()

    /** Deletes the last [count] messages, only those of [authorId] and of the last [days] if given. */
    suspend fun cleanMessages(
        guild: Guild, channel: GuildMessageChannel, count: Int, authorId: Long?, days: Int?, userId: Long
    ): Result {
        val since = days?.let { TimeUtil.getDiscordTimestamp(now().minus(Duration.ofDays(it.toLong())).toEpochMilli()) }
        // Old ones are not limited further, as there are at most 100.
        val result = clean(channel, null, since, count, count, MAX_SCANNED_MANUAL) { authorId == null || it.author.idLong == authorId }
        if (result.deleted > 0) {
            postLog(
                guild, LogChannelType.MODERATION, "messages_cleaned", userId,
                "channel" to "<#${channel.idLong}>",
                "count" to result.deleted.toString(),
                "user" to authorId?.let { "<@$it> (`$it`)" }
            )
        }
        return result
    }

    /** Whether [channel] can be emptied regularly. */
    suspend fun checkSchedule(guild: Guild, channel: GuildMessageChannel): Problem? {
        if (!guild.selfMember.hasPermission(channel, *PERMISSIONS)) return Problem.BOT_PERMISSIONS
        if (service.isProtected(guild.idLong, channel.idLong)) return Problem.PROTECTED
        val others = service.list(guild.idLong).count { it.channelId != channel.idLong }
        return if (others >= MAX_SCHEDULES) Problem.TOO_MANY else null
    }

    /** When a schedule which is set up now runs for the first time. */
    fun firstRun(intervalDays: Int): Instant = now().plus(Duration.ofDays(intervalDays.toLong()))

    suspend fun addSchedule(guild: Guild, channel: GuildMessageChannel, intervalDays: Int, userId: Long): Problem? {
        checkSchedule(guild, channel)?.let { return it }
        persistenceService.ensureGuild(guild.idLong)
        val saved = service.save(guild.idLong, channel.idLong, intervalDays, firstRun(intervalDays).toEpochMilli())
        unfinished.remove(saved.id)
        postLog(
            guild, LogChannelType.GENERAL, "clean_schedule_set", userId,
            "channel" to "<#${channel.idLong}>", "interval_days" to intervalDays.toString()
        )
        return null
    }

    /** Returns false if there is no such schedule. */
    suspend fun removeSchedule(guild: Guild, id: Long, userId: Long): Boolean {
        val removed = service.remove(id, guild.idLong) ?: return false
        unfinished.remove(id)
        postLog(guild, LogChannelType.GENERAL, "clean_schedule_removed", userId, "channel" to "<#${removed.channelId}>")
        return true
    }

    /** Runs everything which is due, one after another. */
    suspend fun runDue(findGuild: (Long) -> Guild?) {
        for (schedule in service.findDue(now().toEpochMilli())) {
            // Unavailable right now, or the bot left. It stays due until the server is back.
            val guild = findGuild(schedule.guildId) ?: continue
            try {
                run(guild, schedule)
            } catch (e: Exception) {
                // One which fails does not stop the others.
                if (e is CancellationException) throw e
                logger.warn { "Failed to run the clean schedule ${schedule.id} of guild ${guild.idLong}: $e" }
            }
        }
    }

    private suspend fun run(guild: Guild, schedule: Schedule) {
        // Otherwise everything would be deleted at once as soon as the feature is turned on again.
        if (!featureService.isActive(guild.idLong, GuildFeature.CLEAN)) return finish(schedule)
        val channel = guild.getChannelById(GuildMessageChannel::class.java, schedule.channelId)
        // It may have been chosen for logs or the like since then.
        if (channel == null || service.isProtected(guild.idLong, schedule.channelId)) return finish(schedule)
        // Removed while the schedules before this one were running.
        if (!service.exists(schedule.id)) return

        // Nothing written after the time it was due, however late this runs and however many runs it takes.
        val before = TimeUtil.getDiscordTimestamp(schedule.nextAt)
        val result = clean(channel, before, null, MAX_PER_RUN, MAX_OLD_PER_RUN, MAX_SCANNED) { true }
        if (result.problem == Problem.ALREADY_RUNNING) return
        if (result.problem != null) logger.debug { "Clean schedule ${schedule.id} of guild ${guild.idLong}: ${result.problem}" }

        val total = unfinished.merge(schedule.id, result.deleted, Int::plus)!!
        // Still due, so the next run goes on. Without any progress it would never end.
        if (result.problem == null && !result.complete && result.deleted > 0) return
        finish(schedule)
        if (total > 0) {
            postLog(
                guild, LogChannelType.MODERATION, "channel_cleaned", null,
                "channel" to "<#${schedule.channelId}>", "count" to total.toString()
            )
        }
    }

    private suspend fun finish(schedule: Schedule) {
        unfinished.remove(schedule.id)
        val interval = Duration.ofDays(schedule.intervalDays.toLong()).toMillis()
        // Keeps the time of day, and leaves out what was missed while the bot was offline.
        val missed = (now().toEpochMilli() - schedule.nextAt) / interval
        service.setNext(schedule.id, schedule.nextAt + (missed + 1) * interval)
    }

    /**
     * Goes from the newest message to the oldest.
     *
     * @param before only messages with a smaller id
     * @param after only messages with a larger id
     * @param max how many messages are deleted at most
     * @param maxOld how many of these may be too old for deleting them together
     * @param maxScanned how many messages are looked at
     */
    private suspend fun clean(
        channel: GuildMessageChannel, before: Long?, after: Long?, max: Int, maxOld: Int, maxScanned: Int,
        accept: (Message) -> Boolean
    ): Result {
        if (!channel.guild.selfMember.hasPermission(channel, *PERMISSIONS)) return Result(Problem.BOT_PERMISSIONS)
        if (!running.add(channel.idLong)) return Result(Problem.ALREADY_RUNNING)
        var deleted = 0
        try {
            var anchor = before
            var chosenCount = 0
            var oldCount = 0
            var scanned = 0
            while (true) {
                val page = channel.iterableHistory.limit(PAGE_SIZE).let { if (anchor == null) it else it.skipTo(anchor) }.await()
                scanned += page.size
                val inTime = page.filter { after == null || it.idLong > after }
                val chosen = inTime.filter { isDeletable(channel, it) && accept(it) }.take(max - chosenCount)
                chosenCount += chosen.size

                val limit = now().minus(BULK_AGE)
                val (recent, old) = chosen.partition { it.timeCreated.toInstant().isAfter(limit) }
                if (recent.size == 1) {
                    if (deleteOne(channel, recent.single())) deleted++
                } else if (recent.isNotEmpty()) {
                    channel.deleteMessagesByIds(recent.map { it.id }).await()
                    deleted += recent.size
                }
                for (message in old) {
                    if (oldCount++ >= maxOld) return Result(null, deleted, complete = false)
                    if (deleteOne(channel, message)) deleted++
                }

                if (page.size < PAGE_SIZE || inTime.size < page.size) return Result(null, deleted)
                if (chosenCount >= max || scanned >= maxScanned) return Result(null, deleted, complete = false)
                anchor = page.last().idLong
            }
        } catch (e: InsufficientPermissionException) {
            logger.debug { "Missing permission in channel ${channel.idLong}: $e" }
            return Result(Problem.BOT_PERMISSIONS, deleted)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.warn { "Failed to clean channel ${channel.idLong} of guild ${channel.guild.idLong}: $e" }
            return Result(Problem.FAILED, deleted)
        } finally {
            running.remove(channel.idLong)
        }
    }

    /** Returns false if somebody else deleted it in the meantime. */
    private suspend fun deleteOne(channel: GuildMessageChannel, message: Message): Boolean {
        // Each one would be a message in the log otherwise. Those deleted together are only one.
        messageCache.ignoreDeletion(message.idLong)
        return try {
            channel.deleteMessageById(message.idLong).await()
            true
        } catch (e: ErrorResponseException) {
            if (e.errorResponse != ErrorResponse.UNKNOWN_MESSAGE) throw e
            false
        }
    }

    private fun isDeletable(channel: GuildMessageChannel, message: Message): Boolean =
        !message.isPinned && message.type.canDelete() &&
            !(message.author.idLong == channel.guild.selfMember.idLong && isInteractive(message))

    /** Links do not count, they are not answered by the bot. */
    private fun isInteractive(message: Message): Boolean = message.componentTree.let { tree ->
        tree.findAll(Button::class.java).any { it.customId != null } || tree.findAll(SelectMenu::class.java).isNotEmpty()
    }

    private suspend fun postLog(
        guild: Guild, type: LogChannelType, title: String, userId: Long?, vararg fields: Pair<String, String?>
    ) {
        val channel = loggingService.getActiveChannels(guild.idLong)[type]
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return
        logMessageSender.enqueue(listOf(channel), LogMessages.of(guild.idLong).clean(title, userId, *fields))
    }

    companion object {
        const val MAX_SCHEDULES = 25

        /** Limit of Discord for one request. */
        private const val PAGE_SIZE = 100

        /** Discord only deletes messages together which are younger than 14 days. The hour is for long runs. */
        private val BULK_AGE: Duration = Duration.ofDays(14).minusHours(1)

        // Per run of a schedule. Older messages take about a second each.
        internal const val MAX_PER_RUN = 1000
        internal const val MAX_OLD_PER_RUN = 200
        private const val MAX_SCANNED = 3000

        /** Somebody is waiting for the answer. */
        private const val MAX_SCANNED_MANUAL = 1000

        private val PERMISSIONS = arrayOf(Permission.VIEW_CHANNEL, Permission.MESSAGE_HISTORY, Permission.MESSAGE_MANAGE)
    }
}
