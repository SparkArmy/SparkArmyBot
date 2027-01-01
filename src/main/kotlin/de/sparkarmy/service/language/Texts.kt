package de.sparkarmy.service.language

import de.sparkarmy.model.BotLanguage
import io.github.oshai.kotlinlogging.KotlinLogging
import net.dv8tion.jda.api.utils.data.DataObject
import java.util.concurrent.ConcurrentHashMap

private val logger = KotlinLogging.logger {}

/**
 * Added: the texts which several people can see, in one language. They are in the "public" part of
 * the EventMessages files. Replies to a single user use its own language through BotCommands instead.
 */
class Texts private constructor(language: BotLanguage) {

    private val templates: Map<String, String> = buildMap {
        val stream = checkNotNull(Texts::class.java.getResourceAsStream("/bc_localization/${language.file}"))
        stream.use { flatten("", DataObject.fromJson(it).getObject("public").toMap()) }
    }

    internal val keys: Map<String, String> get() = templates

    /** The text for [key], with {name} replaced by the value of that name in [args]. */
    operator fun get(key: String, vararg args: Pair<String, Any?>): String {
        val template = templates[key] ?: run {
            // A message with a strange word is better than none.
            logger.error { "There is no text for $key" }
            return key
        }
        if (args.isEmpty()) return template
        // In one pass, so a value containing a placeholder is not replaced again.
        return PLACEHOLDER.replace(template) { match ->
            args.firstOrNull { it.first == match.groupValues[1] }?.second?.toString() ?: match.value
        }
    }

    private fun MutableMap<String, String>.flatten(prefix: String, values: Map<*, *>) {
        for ((key, value) in values) {
            if (value is Map<*, *>) flatten("$prefix$key.", value) else put("$prefix$key", value.toString())
        }
    }

    companion object {
        private val PLACEHOLDER = Regex("\\{(\\w+)}")
        private val all = BotLanguage.entries.associateWith { Texts(it) }

        // Kept in memory, as texts are needed everywhere. Filled by the LanguageService.
        private val chosen = ConcurrentHashMap<Long, BotLanguage>()

        /** Preferred languages of community servers, others have no entry. */
        private val preferred = ConcurrentHashMap<Long, BotLanguage>()

        /** The texts in the language of a server. */
        fun of(guildId: Long): Texts = of(languageOf(guildId))

        fun of(language: BotLanguage): Texts = all.getValue(language)

        /** What was chosen with /language comes first, then the preferred language of a community server. */
        fun languageOf(guildId: Long): BotLanguage = chosen[guildId] ?: preferred[guildId] ?: BotLanguage.GERMAN

        fun isChosen(guildId: Long): Boolean = chosen.containsKey(guildId)

        /** Null if it was not chosen. */
        internal fun setChosen(guildId: Long, language: BotLanguage?) {
            if (language == null) chosen.remove(guildId) else chosen[guildId] = language
        }

        /** Null for servers without the community features. */
        internal fun setPreferred(guildId: Long, language: BotLanguage?) {
            if (language == null) preferred.remove(guildId) else preferred[guildId] = language
        }

        /** After the data of a server was deleted. */
        internal fun forget(guildId: Long) {
            chosen.remove(guildId)
            preferred.remove(guildId)
        }
    }
}
