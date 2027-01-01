package de.sparkarmy.service.wordfilter

import de.sparkarmy.model.LogChannelType
import de.sparkarmy.service.language.Texts
import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.wordfilter.WordFilterService.Config
import de.sparkarmy.service.wordfilter.WordFilterService.Settings
import dev.freya02.botcommands.jda.ktx.coroutines.await
import io.github.freya022.botcommands.api.core.service.annotations.BService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.automod.AutoModResponse
import net.dv8tion.jda.api.entities.automod.AutoModRule
import net.dv8tion.jda.api.entities.automod.AutoModTriggerType
import net.dv8tion.jda.api.entities.automod.build.AutoModRuleData
import net.dv8tion.jda.api.entities.automod.build.TriggerConfig
import net.dv8tion.jda.api.entities.channel.middleman.GuildChannel
import net.dv8tion.jda.api.entities.channel.middleman.GuildMessageChannel
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.exceptions.InsufficientPermissionException
import net.dv8tion.jda.api.requests.ErrorResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * Added: blocks words and patterns with one AutoMod rule per server. Discord does the filtering, so
 * the bot neither reads messages nor needs the intent for their content.
 *
 * Only the rule of the bot is changed. What admins change in it by hand in the server settings is kept.
 */
@BService
class WordFilterManager(
    private val service: WordFilterService,
    private val persistenceService: PersistenceService,
    private val loggingService: LoggingService,
    private val logMessageSender: LogMessageSender
) {

    /** What happened, with its localization key. */
    enum class Result(val key: String) {
        ADDED("wordfilter.added"),
        /** The rule was deleted by hand, and all former words with it. */
        ADDED_TO_NEW_RULE("wordfilter.added_to_new_rule"),
        REMOVED("wordfilter.removed"),
        SAVED("wordfilter.saved"),
        EXISTS("wordfilter.exists"),
        NOT_FOUND("wordfilter.not_found"),
        EMPTY("wordfilter.empty"),
        WORD_TOO_LONG("wordfilter.word_too_long"),
        PATTERN_TOO_LONG("wordfilter.pattern_too_long"),
        TOO_MANY_WORDS("wordfilter.too_many_words"),
        TOO_MANY_PATTERNS("wordfilter.too_many_patterns"),
        TOO_MANY_RULES("wordfilter.too_many_rules"),
        INVALID_PATTERN("wordfilter.invalid_pattern"),
        NEEDS_MANAGE_SERVER("wordfilter.needs_manage_server"),
        NEEDS_TIMEOUT("wordfilter.needs_timeout"),
        FAILED("wordfilter.failed")
    }

    /** @property active null if there is no rule yet */
    data class State(val settings: Settings, val words: List<String>, val patterns: List<String>, val active: Boolean?)

    // Words are added by sending all of them, so two admins at once could undo each other's change.
    private val mutexes = ConcurrentHashMap<Long, Mutex>()

    /** Returns either the state or why it could not be read. */
    suspend fun state(guild: Guild): Pair<State?, Result?> {
        var state: State? = null
        val problem = attempt(guild) {
            val config = service.get(guild.idLong)
            val rule = findRule(retrieveRules(guild), guild, config)
            state = State(
                settings(rule, config), rule?.filteredKeywords.orEmpty(), rule?.filteredRegex.orEmpty(), rule?.isEnabled
            )
            null
        }
        return state to problem
    }

    suspend fun add(guild: Guild, entry: String, isPattern: Boolean, userId: Long): Result = attempt(guild) {
        val text = entry.trim()
        check(text, isPattern)?.let { return@attempt it }

        val config = service.get(guild.idLong)
        val rules = retrieveRules(guild)
        val rule = findRule(rules, guild, config)
        val words = rule?.filteredKeywords.orEmpty()
        val patterns = rule?.filteredRegex.orEmpty()
        when {
            isPattern && text in patterns -> return@attempt Result.EXISTS
            // Discord ignores the case of words.
            !isPattern && words.any { it.equals(text, ignoreCase = true) } -> return@attempt Result.EXISTS
            isPattern && patterns.size >= AutoModRule.MAX_PATTERN_AMOUNT -> return@attempt Result.TOO_MANY_PATTERNS
            !isPattern && words.size >= AutoModRule.MAX_KEYWORD_AMOUNT -> return@attempt Result.TOO_MANY_WORDS
        }
        val settings = settings(rule, config)
        if (rule == null) {
            val keywordRules = rules.count { it.triggerType == AutoModTriggerType.KEYWORD }
            if (keywordRules >= AutoModTriggerType.KEYWORD.maxPerGuild) return@attempt Result.TOO_MANY_RULES
            if (settings.timeoutSeconds > 0 && !canTimeOut(guild)) return@attempt Result.NEEDS_TIMEOUT
        }

        val trigger = trigger(
            if (isPattern) words else words + text, if (isPattern) patterns + text else patterns, rule?.allowlist.orEmpty()
        )
        val ruleId = try {
            if (rule != null) {
                guild.modifyAutoModRuleById(rule.idLong).setTriggerConfig(trigger).await()
                rule.idLong
            } else {
                guild.createAutoModRule(
                    AutoModRuleData.onMessage(RULE_NAME, trigger)
                        .putResponses(responses(guild, settings, null))
                        .setExemptRoles(roles(guild, settings))
                        .setExemptChannels(channels(guild, settings))
                ).await().idLong
            }
        } catch (e: ErrorResponseException) {
            // Only Discord knows which patterns it accepts, they differ from those of Java.
            if (isPattern && e.errorResponse == ErrorResponse.INVALID_FORM_BODY) return@attempt Result.INVALID_PATTERN
            throw e
        }
        persistenceService.ensureGuild(guild.idLong)
        service.save(guild.idLong, Config(ruleId, settings))
        // The word itself is left out, the log may be readable for people who should not see it.
        postLog(guild, "word_added", userId, "kind" to kind(guild, isPattern))
        if (rule == null && config?.ruleId != null) Result.ADDED_TO_NEW_RULE else Result.ADDED
    } ?: Result.ADDED

    suspend fun remove(guild: Guild, entry: String, isPattern: Boolean, userId: Long): Result = attempt(guild) {
        val text = entry.trim()
        val config = service.get(guild.idLong)
        val rule = findRule(retrieveRules(guild), guild, config) ?: return@attempt Result.NOT_FOUND
        val words = if (isPattern) rule.filteredKeywords else rule.filteredKeywords.filterNot { it.equals(text, ignoreCase = true) }
        val patterns = if (isPattern) rule.filteredRegex - text else rule.filteredRegex
        if (words.size == rule.filteredKeywords.size && patterns.size == rule.filteredRegex.size) return@attempt Result.NOT_FOUND

        val settings = settings(rule, config)
        val isEmpty = words.isEmpty() && patterns.isEmpty()
        // Discord does not accept a rule without words. The settings are kept for the next one.
        if (isEmpty) guild.deleteAutoModRuleById(rule.idLong).await()
        else guild.modifyAutoModRuleById(rule.idLong).setTriggerConfig(trigger(words, patterns, rule.allowlist)).await()
        persistenceService.ensureGuild(guild.idLong)
        service.save(guild.idLong, Config(if (isEmpty) null else rule.idLong, settings))
        postLog(guild, "word_removed", userId, "kind" to kind(guild, isPattern))
        Result.REMOVED
    } ?: Result.REMOVED

    /** [change] gets the current settings and returns the new ones. */
    suspend fun configure(guild: Guild, userId: Long, change: (Settings) -> Settings): Result = attempt(guild) {
        val config = service.get(guild.idLong)
        val rule = findRule(retrieveRules(guild), guild, config)
        val settings = change(settings(rule, config))
        if (settings.timeoutSeconds > 0 && !canTimeOut(guild)) return@attempt Result.NEEDS_TIMEOUT

        if (rule != null) {
            guild.modifyAutoModRuleById(rule.idLong)
                .setResponses(responses(guild, settings, rule))
                .setExemptRoles(roles(guild, settings))
                .setExemptChannels(channels(guild, settings))
                .await()
        }
        persistenceService.ensureGuild(guild.idLong)
        // The id is kept if the rule was deleted by hand, so the next word can point that out.
        service.save(guild.idLong, Config(rule?.idLong ?: config?.ruleId, settings))
        postLog(
            guild, "word_filter_changed", userId,
            "alerts" to (settings.alertChannelId?.let { "<#$it>" } ?: Texts.of(guild.idLong)["log.none"]),
            "timeout" to if (settings.timeoutSeconds > 0) LogMessages.of(guild.idLong).duration(settings.timeoutSeconds / 60)
            else Texts.of(guild.idLong)["log.none"],
            "exempt_roles" to settings.exemptRoleIds.size.toString(),
            "exempt_channels" to settings.exemptChannelIds.size.toString()
        )
        Result.SAVED
    } ?: Result.SAVED

    /** Turns the rule on or off together with the feature. Returns null if nothing is left to do. */
    suspend fun setActive(guild: Guild, active: Boolean): Result? {
        // No request for servers which never used the filter.
        val config = service.get(guild.idLong) ?: return null
        return attempt(guild) {
            val rule = findRule(retrieveRules(guild), guild, config)
            if (rule != null && rule.isEnabled != active) {
                guild.modifyAutoModRuleById(rule.idLong).setEnabled(active).await()
            }
            null
        }
    }

    private fun check(text: String, isPattern: Boolean): Result? = when {
        // Only asterisks would block every message.
        text.isEmpty() || (!isPattern && text.trim('*', ' ').isEmpty()) -> Result.EMPTY
        isPattern && text.length > AutoModRule.MAX_PATTERN_LENGTH -> Result.PATTERN_TOO_LONG
        !isPattern && text.length > AutoModRule.MAX_KEYWORD_LENGTH -> Result.WORD_TOO_LONG
        else -> null
    }

    private suspend fun retrieveRules(guild: Guild): List<AutoModRule> = guild.retrieveAutoModRules().await()

    /** Also finds the rule if its id is not stored any more, e.g. after the bot was away for a while. */
    private fun findRule(rules: List<AutoModRule>, guild: Guild, config: Config?): AutoModRule? =
        rules.find { it.idLong == config?.ruleId }
            ?: rules.find { it.creatorIdLong == guild.selfMember.idLong && it.name == RULE_NAME }

    /** The rule counts if there is one, as admins may have changed it in the server settings. */
    private fun settings(rule: AutoModRule?, config: Config?): Settings {
        if (rule == null) return config?.settings ?: Settings()
        val actions = rule.actions.associateBy { it.type }
        return Settings(
            alertChannelId = actions[AutoModResponse.Type.SEND_ALERT_MESSAGE]?.channel?.idLong,
            timeoutSeconds = actions[AutoModResponse.Type.TIMEOUT]?.timeoutDuration?.seconds ?: 0,
            exemptRoleIds = rule.exemptRoles.map { it.idLong },
            exemptChannelIds = rule.exemptChannels.map { it.idLong }
        )
    }

    private fun trigger(words: List<String>, patterns: List<String>, allowed: List<String>) =
        TriggerConfig.keywordFilter(words).addPatterns(patterns).addAllowList(allowed)

    /** Keeps how [rule] blocks messages, e.g. with an own text for the author. */
    private fun responses(guild: Guild, settings: Settings, rule: AutoModRule?): List<AutoModResponse> = listOfNotNull(
        rule?.actions?.find { it.type == AutoModResponse.Type.BLOCK_MESSAGE } ?: AutoModResponse.blockMessage(),
        settings.alertChannelId
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.let { AutoModResponse.sendAlert(it) },
        settings.timeoutSeconds.takeIf { it > 0 }?.let { AutoModResponse.timeoutMember(Duration.ofSeconds(it)) }
    )

    // Deleted roles and channels are left out, Discord would reject them.
    private fun roles(guild: Guild, settings: Settings) = settings.exemptRoleIds.mapNotNull { guild.getRoleById(it) }

    private fun channels(guild: Guild, settings: Settings) =
        settings.exemptChannelIds.mapNotNull { guild.getChannelById(GuildChannel::class.java, it) }

    private fun canTimeOut(guild: Guild) = guild.selfMember.hasPermission(Permission.MODERATE_MEMBERS)

    private fun kind(guild: Guild, isPattern: Boolean) = Texts.of(guild.idLong)[if (isPattern) "log.pattern" else "log.word"]

    private suspend fun attempt(guild: Guild, block: suspend () -> Result?): Result? {
        if (!guild.selfMember.hasPermission(Permission.MANAGE_SERVER)) return Result.NEEDS_MANAGE_SERVER
        return mutexes.computeIfAbsent(guild.idLong) { Mutex() }.withLock {
            try {
                block()
            } catch (e: InsufficientPermissionException) {
                // The permission was removed in the meantime.
                if (e.permission == Permission.MODERATE_MEMBERS) Result.NEEDS_TIMEOUT else Result.NEEDS_MANAGE_SERVER
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                logger.warn { "Failed to access the word filter of guild ${guild.idLong}: $e" }
                Result.FAILED
            }
        }
    }

    private suspend fun postLog(guild: Guild, title: String, userId: Long, vararg fields: Pair<String, String?>) {
        val channel = loggingService.getActiveChannels(guild.idLong)[LogChannelType.GENERAL]
            ?.let { guild.getChannelById(GuildMessageChannel::class.java, it) }
            ?.takeIf { it.canTalk() }
            ?: return
        logMessageSender.enqueue(listOf(channel), LogMessages.of(guild.idLong).wordFilter(title, userId, *fields))
    }

    companion object {
        internal const val RULE_NAME = "SparkArmyBot Wortfilter"
    }
}
