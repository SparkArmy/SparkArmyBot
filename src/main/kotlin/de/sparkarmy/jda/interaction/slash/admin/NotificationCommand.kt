package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.model.notification.NotificationPlatform
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.notification.NotificationService
import de.sparkarmy.service.notification.NotificationService.Notification
import de.sparkarmy.service.notification.TwitchApi
import de.sparkarmy.service.notification.YouTubeApi
import de.sparkarmy.service.notification.YouTubeHub
import de.sparkarmy.service.persistence.PersistenceService
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.commands.application.slash.builder.SlashSubcommandBuilder
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.interactions.InteractionHook
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

private val logger = KotlinLogging.logger {}

/**
 * Command: /notification
 *
 * Added: announces new YouTube videos and Twitch streams.
 */
@Command
@BService
class NotificationCommand(
    private val service: NotificationService,
    private val hub: YouTubeHub,
    private val youTube: YouTubeApi,
    private val twitch: TwitchApi,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.NOTIFICATIONS) != true) return

        manager.ofSubcommands("notification") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("create", ::create) {
                description = "Announces new videos or streams"
                option("platform") {
                    description = "YouTube or Twitch"
                    usePredefinedChoices = true
                }
                option("source") { description = "Whose videos or streams: name, link or YouTube channel ID" }
                option("channel") { description = "Where they are announced" }
                option("role") { description = "Role to ping" }
                textOption()
                customOption("localizationContext")
            }
            subcommand("edit", ::edit) {
                description = "Changes a notification"
                idOption()
                option("channel") { description = "New channel" }
                option("role") { description = "New role to ping" }
                textOption()
                option("removeRole") { description = "Ping nobody any more" }
                option("resetText") { description = "Use the default text again" }
                customOption("localizationContext")
            }
            subcommand("delete", ::delete) {
                description = "Deletes a notification, messages already posted stay"
                idOption()
                customOption("localizationContext")
            }
            subcommand("list", ::list) {
                description = "Lists all notifications"
                customOption("localizationContext")
            }
        }
    }

    private fun SlashSubcommandBuilder.idOption() {
        option("id") { description = "Number from /notification list" }
    }

    private fun SlashSubcommandBuilder.textOption() {
        option("text") {
            description = "Own text; {name}, {title} and {link} are replaced, \\n starts a new line"
            lengthRange(1..NotificationService.MAX_TEXT_LENGTH)
        }
    }

    suspend fun create(
        event: GuildSlashEvent,
        platform: NotificationPlatform,
        source: String,
        channel: GuildMessageChannel,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        role: Role? = null,
        text: String? = null
    ) {
        if (!checkAdmin(event, localizationContext)) return
        val configured = if (platform == NotificationPlatform.YOUTUBE) hub.isConfigured else twitch.isConfigured
        val problem = if (!configured) "notification.not_configured" else checkTarget(channel, role)
        if (problem != null) {
            event.replyLocalizedEphemeral(localizationContext, problem).queue()
            return
        }

        // Asks YouTube or Twitch, which may take longer than Discord's 3 second reply window.
        val hook = event.deferReply(true).await()
        val guildId = event.guild.idLong
        val [sourceId, sourceName] = when (platform) {
            NotificationPlatform.YOUTUBE -> when (val result = youTube.findChannel(source)) {
                is YouTubeApi.Result.Found -> result.id to (result.name ?: result.id)
                YouTubeApi.Result.NotFound -> return answer(hook, localizationContext, "notification.source_not_found")
                YouTubeApi.Result.IdNeeded -> return answer(hook, localizationContext, "notification.id_needed")
                YouTubeApi.Result.Failed -> return answer(hook, localizationContext, "notification.lookup_failed")
            }
            NotificationPlatform.TWITCH -> {
                val login = TwitchApi.findLogin(source)
                val streamer = try {
                    login?.let { twitch.findStreamer(it) }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    logger.warn { "Failed to look up a Twitch streamer: ${generateSequence<Throwable>(e) { it.cause }.last()}" }
                    return answer(hook, localizationContext, "notification.lookup_failed")
                }
                if (streamer == null) return answer(hook, localizationContext, "notification.source_not_found")
                streamer.id to streamer.name
            }
        }

        val existing = service.list(guildId)
        if (existing.any { it.platform == platform && it.sourceId == sourceId && it.channelId == channel.idLong }) {
            return answer(hook, localizationContext, "notification.exists")
        }
        if (existing.size >= MAX_PER_GUILD) return answer(hook, localizationContext, "notification.too_many")

        persistenceService.ensureGuild(guildId)
        val saved = service.save(
            Notification(
                guildId = guildId,
                platform = platform,
                sourceId = sourceId,
                sourceName = sourceName,
                channelId = channel.idLong,
                roleId = role?.idLong,
                text = text?.let(::withLineBreaks)
            )
        )
        val key = if (cannotPing(channel, role)) "notification.created_no_ping" else "notification.created"
        answer(hook, localizationContext, key, "id" to saved.id, "name" to sourceName)
        log(event, "notification_created", saved)
        // Last, as it asks the hub of YouTube.
        if (platform == NotificationPlatform.YOUTUBE) hub.updateSubscriptions()
    }

    suspend fun edit(
        event: GuildSlashEvent,
        id: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        channel: GuildMessageChannel? = null,
        role: Role? = null,
        text: String? = null,
        removeRole: Boolean? = null,
        resetText: Boolean? = null
    ) {
        if (!checkAdmin(event, localizationContext)) return
        val current = service.find(id, event.guild.idLong)
        val problem = if (current == null) "notification.not_found" else checkTarget(channel, role)
        if (current == null || problem != null) {
            event.replyLocalizedEphemeral(localizationContext, problem!!).queue()
            return
        }
        val saved = service.save(
            current.copy(
                channelId = channel?.idLong ?: current.channelId,
                roleId = if (removeRole == true) null else role?.idLong ?: current.roleId,
                text = if (resetText == true) null else text?.let(::withLineBreaks) ?: current.text
            )
        )
        val target = event.guild.getChannelById(GuildMessageChannel::class.java, saved.channelId)
        val noPing = target != null && cannotPing(target, saved.roleId?.let { event.guild.getRoleById(it) })
        event.replyLocalizedEphemeral(localizationContext, if (noPing) "notification.updated_no_ping" else "notification.updated").queue()
        log(event, "notification_changed", saved)
    }

    suspend fun delete(
        event: GuildSlashEvent,
        id: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!checkAdmin(event, localizationContext)) return
        val notification = service.find(id, event.guild.idLong) ?: run {
            event.replyLocalizedEphemeral(localizationContext, "notification.not_found").queue()
            return
        }
        service.delete(id)
        event.replyLocalizedEphemeral(localizationContext, "notification.deleted").queue()
        log(event, "notification_deleted", notification)
    }

    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!checkAdmin(event, localizationContext)) return
        val notifications = service.list(event.guild.idLong)
        if (notifications.isEmpty()) {
            event.replyLocalizedEphemeral(localizationContext, "notification.list_empty").queue()
            return
        }
        val lines = notifications.map {
            val role = it.roleId?.let { id -> " · <@&$id>" }.orEmpty()
            "`#${it.id}` ${it.platform.displayName} · ${LogMessages.userText(it.sourceName, 100)} · <#${it.channelId}>$role"
        }
        // Whole lines only, as Discord rejects longer messages.
        var length = 0
        val shown = lines.takeWhile { line ->
            length += line.length + 1
            length < Message.MAX_CONTENT_LENGTH - 2
        }
        event.reply(shown.joinToString("\n") + if (shown.size < lines.size) "\n…" else "")
            .setAllowedMentions(emptyList<Message.MentionType>())
            .setEphemeral(true)
            .queue()
    }

    private fun checkAdmin(event: GuildSlashEvent, ctx: AppLocalizationContext): Boolean {
        if (event.member.hasPermission(Permission.ADMINISTRATOR)) return true
        event.replyLocalizedEphemeral(ctx, "notification.permission_denied").queue()
        return false
    }

    /** Localization key of what is wrong, or null. */
    private fun checkTarget(channel: GuildMessageChannel?, role: Role?): String? = when {
        channel?.canTalk() == false -> "notification.cannot_send"
        role?.isPublicRole == true -> "notification.role_everyone"
        else -> null
    }

    private fun cannotPing(channel: GuildMessageChannel, role: Role?): Boolean = role != null && !role.isMentionable &&
        !channel.guild.selfMember.hasPermission(channel, Permission.MESSAGE_MENTION_EVERYONE)

    /** Line breaks cannot be typed into command options. */
    private fun withLineBreaks(text: String) = text.replace("\\n", "\n")

    private suspend fun answer(
        hook: InteractionHook, ctx: AppLocalizationContext, key: String, vararg args: Pair<String, Any>
    ) {
        hook.sendMessage(ctx.localizeUser(key, *args))
            .setAllowedMentions(emptyList<Message.MentionType>())
            .setEphemeral(true)
            .await()
    }

    private suspend fun log(event: GuildSlashEvent, title: String, notification: Notification) {
        val channel = loggingService.getActiveChannels(event.guild.idLong)[LogChannelType.GENERAL]
            ?.let { event.guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return
        logMessageSender.enqueue(
            listOf(channel),
            LogMessages.of(event.guild.idLong).notification(
                title, notification.id, notification.platform.displayName, notification.sourceName,
                notification.channelId, notification.roleId, event.user.idLong
            )
        )
    }

    private companion object {
        const val MAX_PER_GUILD = 50
    }
}
