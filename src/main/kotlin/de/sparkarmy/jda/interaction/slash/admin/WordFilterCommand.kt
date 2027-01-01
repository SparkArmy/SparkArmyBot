package de.sparkarmy.jda.interaction.slash.admin

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.database.table.Guilds
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.service.wordfilter.WordFilterManager
import de.sparkarmy.service.wordfilter.WordFilterManager.State
import de.sparkarmy.service.wordfilter.WordFilterService.Settings
import dev.freya02.botcommands.jda.ktx.coroutines.await
import dev.freya02.botcommands.jda.ktx.messages.MessageCreate
import io.github.freya022.botcommands.api.commands.annotations.Command
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandManager
import io.github.freya022.botcommands.api.commands.application.provider.GuildApplicationCommandProvider
import io.github.freya022.botcommands.api.commands.application.slash.GuildSlashEvent
import io.github.freya022.botcommands.api.components.SelectMenus
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.freya022.botcommands.api.localization.annotations.LocalizationBundle
import io.github.freya022.botcommands.api.localization.context.AppLocalizationContext
import io.github.freya022.botcommands.api.localization.context.localizeUser
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.components.selections.EntitySelectMenu
import net.dv8tion.jda.api.components.selections.EntitySelectMenu.DefaultValue
import net.dv8tion.jda.api.components.selections.EntitySelectMenu.SelectTarget
import net.dv8tion.jda.api.entities.automod.AutoModRule
import net.dv8tion.jda.api.entities.channel.ChannelType
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.events.interaction.component.GenericComponentInteractionCreateEvent
import net.dv8tion.jda.api.utils.FileUpload
import net.dv8tion.jda.api.utils.messages.MessageCreateData
import net.dv8tion.jda.api.utils.messages.MessageEditData
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.awt.Color
import kotlin.time.Duration.Companion.minutes
import net.dv8tion.jda.api.entities.Guild as JDAGuild

/**
 * Command: /wordfilter
 *
 * Added: words and patterns which the AutoMod of Discord blocks, see [WordFilterManager].
 */
@Command
@BService
class WordFilterCommand(
    private val manager: WordFilterManager,
    private val selectMenus: SelectMenus
) : GuildApplicationCommandProvider {

    override fun declareGuildApplicationCommands(manager: GuildApplicationCommandManager) {
        val guildEntity = transaction {
            Guild.find { Guilds.id eq manager.guild.idLong }.firstOrNull()
        }
        if (guildEntity?.guildFeatures?.contains(GuildFeature.WORDFILTER) != true) return

        manager.ofSubcommands("wordfilter") {
            userPermissions += Permission.ADMINISTRATOR
            subcommand("add", ::add) {
                description = "Blocks a word or a regex pattern"
                option("entry") { description = "Whole word; *word* also blocks it inside of other words" }
                option("regex") { description = "Whether this is a regex pattern (Rust syntax)" }
                customOption("localizationContext")
            }
            subcommand("remove", ::remove) {
                description = "Allows a word or a regex pattern again"
                option("entry") { description = "Exactly as shown in the list" }
                option("regex") { description = "Whether this is a regex pattern" }
                customOption("localizationContext")
            }
            subcommand("list", ::list) {
                description = "Shows all blocked words, patterns and the exceptions"
                customOption("localizationContext")
            }
            subcommand("setup", ::setup) {
                description = "Sets reports, timeout and exceptions"
                customOption("localizationContext")
            }
        }
    }

    suspend fun add(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        entry: String,
        regex: Boolean = false
    ) = answer(event, localizationContext) {
        localizationContext.localizeUser(manager.add(event.guild, entry, regex, event.user.idLong).key)
    }

    suspend fun remove(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext,
        entry: String,
        regex: Boolean = false
    ) = answer(event, localizationContext) {
        localizationContext.localizeUser(manager.remove(event.guild, entry, regex, event.user.idLong).key)
    }

    suspend fun list(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            hook.sendMessage(localizationContext.localizeUser("wordfilter.permission_denied")).setEphemeral(true).await()
            return
        }
        val (state, problem) = manager.state(event.guild)
        if (state == null) {
            hook.sendMessage(localizationContext.localizeUser(problem!!.key)).setEphemeral(true).await()
            return
        }
        val summary = summary(localizationContext, state)
        val entries = (state.words.sortedBy { it.lowercase() } + state.patterns.map { "regex: $it" }).joinToString("\n")
        // Backticks would end the block, and up to 1000 words do not fit into a message.
        val fits = entries.length <= MAX_INLINE && '`' !in entries
        val message = hook.sendMessage(if (fits && entries.isNotEmpty()) "$summary\n```\n$entries\n```" else summary)
        if (!fits) message.addFiles(FileUpload.fromData(entries.toByteArray(), "wordfilter.txt"))
        message.setEphemeral(true).await()
    }

    suspend fun setup(
        event: GuildSlashEvent,
        @LocalizationBundle("EventMessages") localizationContext: AppLocalizationContext
    ) {
        val hook = event.deferReply(true).await()
        if (!event.member.hasPermission(Permission.ADMINISTRATOR)) {
            hook.sendMessage(localizationContext.localizeUser("wordfilter.permission_denied")).setEphemeral(true).await()
            return
        }
        val (state, problem) = manager.state(event.guild)
        if (state == null) hook.sendMessage(localizationContext.localizeUser(problem!!.key)).setEphemeral(true).await()
        else hook.sendMessage(panel(localizationContext, event.guild, state)).setEphemeral(true).await()
    }

    private fun summary(ctx: AppLocalizationContext, state: State) = listOfNotNull(
        ctx.localizeUser(
            "wordfilter.counts",
            "words" to state.words.size, "maxWords" to AutoModRule.MAX_KEYWORD_AMOUNT,
            "patterns" to state.patterns.size, "maxPatterns" to AutoModRule.MAX_PATTERN_AMOUNT
        ),
        if (state.active == false) ctx.localizeUser("wordfilter.inactive") else null,
        describe(ctx, state.settings),
        ctx.localizeUser("wordfilter.always_exempt")
    ).joinToString("\n")

    private fun describe(ctx: AppLocalizationContext, settings: Settings): String {
        val none = ctx.localizeUser("wordfilter.none")
        // Discord only accepts 2000 characters, so not every exception may be shown.
        fun names(ids: List<Long>, prefix: String) = when {
            ids.isEmpty() -> none
            ids.size > MAX_SHOWN -> ids.take(MAX_SHOWN).joinToString(" ") { "<$prefix$it>" } + " +${ids.size - MAX_SHOWN}"
            else -> ids.joinToString(" ") { "<$prefix$it>" }
        }
        return listOf(
            "alerts" to (settings.alertChannelId?.let { "<#$it>" } ?: none),
            "timeout" to (if (settings.timeoutSeconds > 0) duration(settings.timeoutSeconds) else none),
            "exempt_roles" to names(settings.exemptRoleIds, "@&"),
            "exempt_channels" to names(settings.exemptChannelIds, "#")
        ).joinToString("\n") { (key, value) -> "**${ctx.localizeUser("wordfilter.$key")}:** $value" }
    }

    /** Every choice is saved right away. */
    private suspend fun panel(
        ctx: AppLocalizationContext, guild: JDAGuild, state: State, notice: String? = null
    ): MessageCreateData {
        val settings = state.settings
        val alerts = selectMenus.entitySelectMenu(SelectTarget.CHANNEL).ephemeral {
            setChannelTypes(ChannelType.TEXT)
            setRequiredRange(0, 1)
            setPlaceholder(ctx.localizeUser("wordfilter.alerts"))
            setDefaultValues(channelDefaults(guild, listOfNotNull(settings.alertChannelId)))
            timeout(TIMEOUT)
            bindTo { event ->
                val id = event.values.firstOrNull()?.idLong
                change(event, ctx) { it.copy(alertChannelId = id) }
            }
        }
        val timeouts = selectMenus.stringSelectMenu().ephemeral {
            addOption(ctx.localizeUser("wordfilter.no_timeout"), "0")
            // Also offers what was set by hand in the server settings.
            (TIMEOUTS + settings.timeoutSeconds).filter { it > 0 }.toSortedSet().forEach {
                addOption("${ctx.localizeUser("wordfilter.timeout")}: ${duration(it)}", it.toString())
            }
            setDefaultValues(settings.timeoutSeconds.toString())
            timeout(TIMEOUT)
            bindTo { event ->
                val seconds = event.values.first().toLong()
                change(event, ctx) { it.copy(timeoutSeconds = seconds) }
            }
        }
        val roles = selectMenus.entitySelectMenu(SelectTarget.ROLE).ephemeral {
            setRequiredRange(0, AutoModRule.MAX_EXEMPT_ROLES)
            setPlaceholder(ctx.localizeUser("wordfilter.exempt_roles"))
            setDefaultValues(settings.exemptRoleIds.filter { guild.getRoleById(it) != null }.map { DefaultValue.role(it) })
            timeout(TIMEOUT)
            bindTo { event ->
                val ids = event.values.map { it.idLong }
                change(event, ctx) { it.copy(exemptRoleIds = ids) }
            }
        }
        val channels = selectMenus.entitySelectMenu(SelectTarget.CHANNEL).ephemeral {
            // A menu allows fewer than the 50 of Discord. More are only possible in the server settings.
            setRequiredRange(0, EntitySelectMenu.OPTIONS_MAX_AMOUNT)
            setPlaceholder(ctx.localizeUser("wordfilter.exempt_channels"))
            setDefaultValues(channelDefaults(guild, settings.exemptChannelIds))
            timeout(TIMEOUT)
            bindTo { event ->
                val ids = event.values.map { it.idLong }
                change(event, ctx) { it.copy(exemptChannelIds = ids) }
            }
        }
        // The reports contain the blocked messages.
        val isPublic = settings.alertChannelId?.let { guild.getChannelById(GuildChannel::class.java, it) }
            ?.let { guild.publicRole.hasPermission(it, Permission.VIEW_CHANNEL) } == true

        return MessageCreate(useComponentsV2 = true) {
            container {
                accentColor = Color(0x34, 0x98, 0xDB)
                text("### ${ctx.localizeUser("wordfilter.title")}\n${ctx.localizeUser("wordfilter.intro")}")
                separator()
                text("${describe(ctx, settings)}\n\n${ctx.localizeUser("wordfilter.always_exempt")}")
                actionRow(alerts)
                actionRow(timeouts)
                actionRow(roles)
                actionRow(channels)
                val notices = listOfNotNull(notice, if (isPublic) ctx.localizeUser("wordfilter.public_alerts") else null)
                if (notices.isNotEmpty()) text(notices.joinToString("\n"))
            }
        }
    }

    private fun channelDefaults(guild: JDAGuild, ids: List<Long>) = ids
        .filter { guild.getChannelById(GuildChannel::class.java, it) != null }
        .take(EntitySelectMenu.OPTIONS_MAX_AMOUNT)
        .map { DefaultValue.channel(it) }

    private suspend fun change(
        event: GenericComponentInteractionCreateEvent, ctx: AppLocalizationContext, change: (Settings) -> Settings
    ) {
        val guild = event.guild ?: return
        // The permission may be gone since the command was used.
        if (event.member?.hasPermission(Permission.ADMINISTRATOR) != true) {
            event.reply(ctx.localizeUser("wordfilter.permission_denied")).setEphemeral(true).await()
            return
        }
        event.deferEdit().await()
        val result = manager.configure(guild, event.user.idLong, change)
        // Shows what is really set now, also if the change was refused.
        val state = manager.state(guild).first
        val notice = ctx.localizeUser(result.key)
        if (state == null) event.hook.sendMessage(notice).setEphemeral(true).await()
        else event.hook.editOriginal(MessageEditData.fromCreateData(panel(ctx, guild, state, notice))).useComponentsV2().await()
    }

    /** [action] returns the answer. */
    private suspend fun answer(event: GuildSlashEvent, ctx: AppLocalizationContext, action: suspend () -> String) {
        val hook = event.deferReply(true).await()
        val text = if (event.member.hasPermission(Permission.ADMINISTRATOR)) action()
        else ctx.localizeUser("wordfilter.permission_denied")
        hook.sendMessage(text).setEphemeral(true).await()
    }

    /** Short and the same in both languages. */
    private fun duration(seconds: Long) = when {
        seconds % 86_400 == 0L -> "${seconds / 86_400} d"
        seconds % 3600 == 0L -> "${seconds / 3600} h"
        seconds % 60 == 0L -> "${seconds / 60} min"
        else -> "$seconds s"
    }

    private companion object {
        /** Discord only allows changing the message for 15 minutes after a click. */
        val TIMEOUT = 14.minutes
        val TIMEOUTS = listOf<Long>(60, 300, 600, 3600, 86_400, 604_800)
        const val MAX_INLINE = 900
        const val MAX_SHOWN = 10
    }
}
