package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.config.Discord
import de.sparkarmy.jda.listener.ActivityManager
import de.sparkarmy.jda.listener.ActivityManager.Entry
import de.sparkarmy.model.BotActivity
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Message
import net.dv8tion.jda.api.utils.FileUpload
import net.dv8tion.jda.api.utils.MarkdownSanitizer

/**
 * Command: /bot-status
 *
 * Added: the entries [ActivityManager] shows as the status of the bot. They apply to all servers, so the
 * command only exists on the server of the developers. It is no feature, as admins should not turn it on.
 */
@Command
@BService
class BotStatusCommand(
    private val activityManager: ActivityManager,
    private val discord: Discord
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        if (manager.guild.idLong != discord.developerGuildId) return

        manager.ofSubcommands("bot-status") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("add", ::add) {
                description = "Adds a status, the bot picks one of them every 10 minutes"
                option("type") {
                    description = "What is shown in front of the text"
                    usePredefinedChoices = true
                }
                option("text") { description = "Up to 128 characters" }
                option("link") { description = "Only for streams: twitch.tv/... or youtube.com/watch?v=..." }
                customOption("localizationContext")
            }
            subcommand("list", ::list) {
                description = "Shows all entries with their numbers"
                customOption("localizationContext")
            }
            subcommand("remove", ::remove) {
                description = "Removes an entry"
                option("number") { description = "As shown in the list" }
                customOption("localizationContext")
            }
            subcommand("show", ::show) {
                description = "Shows an entry right away"
                option("number") { description = "As shown in the list" }
                customOption("localizationContext")
            }
        }
    }

    suspend fun add(
        event: GuildSlashEvent,
        type: BotActivity,
        text: String,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        link: String? = null
    ) = answer(event, localizationContext) {
        val url = link?.trim()
        val problem = activityManager.check(type, text, url)
        if (problem != null) localizationContext.localizeUser(problem.key)
        else {
            val id = activityManager.add(event.jda, type, text, url)
            localizationContext.localizeUser("bot_status.added", "entry" to describe(localizationContext, Entry(id, type, text.trim(), url)))
        }
    }

    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = answer(event, localizationContext) {
        activityManager.entries().joinToString("\n") { describe(localizationContext, it) }
            .ifEmpty { localizationContext.localizeUser("bot_status.list_empty") }
    }

    suspend fun remove(
        event: GuildSlashEvent,
        number: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = answer(event, localizationContext) {
        result(localizationContext, "bot_status.removed", activityManager.remove(event.jda, number))
    }

    suspend fun show(
        event: GuildSlashEvent,
        number: Long,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) = answer(event, localizationContext) {
        result(localizationContext, "bot_status.shown", activityManager.show(event.jda, number))
    }

    private fun result(ctx: AppLocalizationContext, key: String, entry: Entry?) =
        if (entry == null) ctx.localizeUser("bot_status.not_found") else ctx.localizeUser(key, "entry" to describe(ctx, entry))

    private fun describe(ctx: AppLocalizationContext, entry: Entry) =
        "`${entry.id}` **${ctx.localizeUser("bot_status.type_${entry.activity.name.lowercase()}")}:** ${MarkdownSanitizer.escape(entry.text)}" +
            entry.url?.let { " · <$it>" }.orEmpty()

    /** [action] returns the text of the answer. */
    private suspend fun answer(event: GuildSlashEvent, ctx: AppLocalizationContext, action: suspend () -> String) {
        val hook = event.deferReply(true).await()
        // Discord may still know the command on another server if the config was changed.
        val isAllowed = event.guild.idLong == discord.developerGuildId && event.member.hasPermission(Permission.ADMINISTRATOR)
        val text = if (isAllowed) action() else ctx.localizeUser("bot_status.permission_denied")
        // A long list does not fit into a message.
        val message = if (text.length <= Message.MAX_CONTENT_LENGTH) hook.sendMessage(text)
        else hook.sendFiles(FileUpload.fromData(text.toByteArray(), "bot-status.txt"))
        message.setAllowedMentions(emptyList<Message.MentionType>()).setEphemeral(true).await()
    }
}
