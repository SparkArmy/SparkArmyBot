package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.data.cache.GuildCacheView
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.feature.FeatureService
import de.sparkarmy.service.feature.FeatureService.Result
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.wordfilter.WordFilterManager
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.components.Buttons
import io.github.freya022.botcommands.api.components.SelectMenus
import io.github.freya022.botcommands.api.components.event.ButtonEvent
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import io.github.freya022.botcommands.api.localization.context.replyLocalizedEphemeral
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.future.await
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.utils.TimeFormat
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import java.awt.Color
import kotlin.time.Duration.Companion.minutes

private val logger = KotlinLogging.logger { }

/**
 * Command: /features
 *
 * Added: turns features on and off without a restart. What is chosen in the menu is only shown;
 * the button at the bottom saves it and updates the commands, which [FeatureService] limits.
 */
@Command
@BService
class FeaturesCommand(
    private val service: FeatureService,
    private val guildCacheView: GuildCacheView,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender,
    private val wordFilterManager: WordFilterManager,
    private val buttons: Buttons,
    private val selectMenus: SelectMenus
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        // Available regardless of the features, otherwise nobody could turn on the first one.
        manager.slashCommand("features", function = ::features) {
            description = "Turn features of the bot on or off"
            userPermissions += Permission.ADMINISTRATOR
            customOption("localizationContext")
        }
    }

    suspend fun features(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            event.replyLocalizedEphemeral(localizationContext, "features.permission_denied").queue()
            return
        }
        event.deferReply(true).await()
        // The server may not be stored yet if the bot has just joined it.
        guildCacheView.save(event.guild)

        val state = service.state(event.guild.idLong)
        event.hook.sendMessage(panel(localizationContext, state, state.active)).setEphemeral(true).await()
    }

    /** @param wanted what is chosen in the menu, but not saved yet */
    private suspend fun panel(
        ctx: AppLocalizationContext,
        state: FeatureService.State,
        wanted: Set<GuildFeature>,
        notice: String? = null
    ): MessageCreateData {
        val menu = selectMenus.stringSelectMenu().ephemeral {
            GuildFeature.CONFIGURABLE.forEach { addOption(label(ctx, it), it.name) }
            // Choosing nothing turns everything off.
            setRequiredRange(0, GuildFeature.CONFIGURABLE.size)
            setDefaultValues(wanted.map { it.name })
            setPlaceholder(ctx.localizeUser("features.placeholder"))
            timeout(TIMEOUT)
            bindTo { event ->
                val chosen = GuildFeature.CONFIGURABLE.filterTo(linkedSetOf()) { it.name in event.values }
                event.editMessage(MessageEditData.fromCreateData(panel(ctx, state, chosen))).useComponentsV2().await()
            }
        }
        val release = buttons.success(ctx.localizeUser("features.release_button")).ephemeral {
            timeout(TIMEOUT)
            bindTo { event -> release(event, ctx, state, wanted) }
        }

        return MessageCreate(useComponentsV2 = true) {
            container {
                accentColor = if (wanted == state.active) Color(0x34, 0x98, 0xDB) else Color(0xF1, 0xC4, 0x0F)
                text("### ${ctx.localizeUser("features.title")}\n${ctx.localizeUser("features.intro")}")
                separator()
                text(GuildFeature.CONFIGURABLE.joinToString("\n") { line(ctx, it, it in state.active, it in wanted) })
                actionRow(menu)
                separator()
                text(listOfNotNull(notice, limit(ctx, state)).joinToString("\n\n"))
                actionRow(release.withDisabled(wanted == state.active || state.remaining == 0))
            }
        }
    }

    private fun line(ctx: AppLocalizationContext, feature: GuildFeature, active: Boolean, wanted: Boolean): String {
        val change = when {
            wanted && !active -> " · ${ctx.localizeUser("features.will_enable")}"
            active && !wanted -> " · ${ctx.localizeUser("features.will_disable")}"
            else -> ""
        }
        return "${if (wanted) "🟢" else "⚪"} **${label(ctx, feature)}**: " +
            ctx.localizeUser("features.about.${feature.name}") + change
    }

    private fun label(ctx: AppLocalizationContext, feature: GuildFeature) =
        ctx.localizeUser("features.label.${feature.name}")

    private fun limit(ctx: AppLocalizationContext, state: FeatureService.State): String {
        val nextAt = state.nextAt
            ?: return ctx.localizeUser("features.remaining", "count" to state.remaining, "max" to FeatureService.MAX_RELEASES)
        return ctx.localizeUser("features.limit_reached", "time" to TimeFormat.RELATIVE.format(nextAt))
    }

    private suspend fun release(
        event: ButtonEvent,
        ctx: AppLocalizationContext,
        shown: FeatureService.State,
        wanted: Set<GuildFeature>
    ) {
        val guild = event.guild ?: return
        // The permission may be gone since the command was used.
        if (event.member?.hasPermission(Permission.ADMINISTRATOR) != true) {
            event.replyLocalizedEphemeral(ctx, "features.permission_denied").await()
            return
        }
        // Discord may take longer than the 3 seconds in which an answer is due.
        event.deferEdit().await()

        val result = service.release(guild.idLong, shown.active, wanted) {
            val update = event.context.applicationCommandsContext
                .updateGuildApplicationCommands(guild, force = false).await()
            update.updateExceptions.forEach {
                logger.error(it.throwable) { "Failed to declare commands of guild ${guild.idLong}" }
            }
            update.updateExceptions.isEmpty()
        }

        val state = service.state(guild.idLong)
        // What was chosen is kept if the user can simply try again.
        val chosen = if (result == Result.FAILED || result == Result.BUSY) wanted else state.active
        // Changed: also names problems with the word filter, see below.
        val notice = listOfNotNull(
            ctx.localizeUser("features.result.${result.name}"),
            if (result == Result.RELEASED) updateWordFilter(guild, ctx, shown.active, wanted) else null
        ).joinToString("\n")
        event.hook.editOriginal(MessageEditData.fromCreateData(panel(ctx, state, chosen, notice)))
            .useComponentsV2().await()

        if (result == Result.RELEASED) afterRelease(guild, event.user.idLong, shown.active, wanted)
    }

    /**
     * Added: Discord would keep filtering after the feature is turned off, so its rule is turned off as
     * well. Returns what to tell the user if that did not work.
     */
    private suspend fun updateWordFilter(
        guild: Guild, ctx: AppLocalizationContext, before: Set<GuildFeature>, after: Set<GuildFeature>
    ): String? {
        val active = GuildFeature.WORDFILTER in after
        if (active == GuildFeature.WORDFILTER in before) return null
        val problem = wordFilterManager.setActive(guild, active) ?: return null
        return ctx.localizeUser("wordfilter.switch_failed") + " " + ctx.localizeUser(problem.key)
    }

    private suspend fun afterRelease(guild: Guild, userId: Long, before: Set<GuildFeature>, after: Set<GuildFeature>) {
        val names = { features: Set<GuildFeature> -> features.map { it.identifier } }
        val channel = loggingService.getLogChannel(guild.idLong, LogChannelType.GENERAL)
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
        // Also when logging itself was turned off, as that should not happen unnoticed.
        if (channel != null) {
            logMessageSender.send(listOf(channel), LogMessages.of(guild.idLong).features(names(after - before), names(before - after), userId))
        }
    }

    private companion object {
        /** Discord only allows changing the message for 15 minutes after a click. */
        val TIMEOUT = 14.minutes
    }
}
