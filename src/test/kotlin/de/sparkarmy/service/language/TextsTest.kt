package de.sparkarmy.service.language

import de.sparkarmy.database.entity.Guild
import de.sparkarmy.jda.listener.LanguageListener
import de.sparkarmy.model.BotLanguage
import de.sparkarmy.model.feedback.FeedbackStatus
import de.sparkarmy.model.honeypot.ModerationAction
import de.sparkarmy.service.logging.LogMessages
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.interactions.DiscordLocale
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import net.dv8tion.jda.api.entities.Guild as JDAGuild

/** Added: the texts several people can see. */
class TextsTest {

    private val german = Texts.of(BotLanguage.GERMAN).keys
    private val source = File("src/main/kotlin").walk().filter { it.extension == "kt" }.associate { it.name to it.readText() }

    @AfterEach
    fun reset() = Texts.forget(GUILD)

    @Test
    fun `all languages have the same texts with the same placeholders`() {
        fun placeholders(texts: Map<String, String>) =
            texts.mapValues { (_, text) -> Regex("\\{\\w+}").findAll(text).map { it.value }.toSortedSet() }
        for (language in BotLanguage.entries) {
            assertEquals(placeholders(german), placeholders(Texts.of(language).keys), "$language")
        }
    }

    @Test
    fun `every key in the code has a text`() {
        val sections = german.keys.map { it.substringBefore('.') }.toSet()
        // Keys with $ are put together from enums, see the next test.
        val direct = Regex("(?i)texts(?:\\.of\\([^)]*\\))?\\[([^]]*)]").findAll(source.values.joinToString("\n"))
            .flatMap { call -> Regex("\"(\\w+\\.\\w+)\"").findAll(call.groupValues[1]).map { it.groupValues[1] } }
            .filter { it.substringBefore('.') in sections }.toSet()
        assertTrue(direct.size > 50) { "Only found $direct" }
        assertEquals(emptySet<String>(), direct - german.keys)

        // Fields are always pairs, in these files only.
        val files = listOf("LogMessages.kt", "ServerLogListener.kt", "ArchiveManager.kt", "WordFilterManager.kt")
        val fields = files.flatMap { file ->
            source.getValue(file).lines().filterNot { "texts[" in it || "Texts.of" in it && "log.none" !in it }
                .flatMap { line -> Regex("^\\s*\"([a-z_]+)\" to|, \"([a-z_]+)\" to").findAll(line).map { it.groupValues[1] + it.groupValues[2] } }
        }.toSet() - "rate_limit_per_user" // Name of Discord, not ours.
        assertTrue(fields.size > 40) { "Only found $fields" }
        assertEquals(emptySet<String>(), fields.map { "field.$it" }.toSet() - german.keys)

        // Titles end like this, settings are followed by a condition.
        val titles = source.values.flatMap { text ->
            Regex("\"([a-z]+(?:_[a-z]+)*_(?:created|changed|deleted|added|removed|archived|restored))\"").findAll(text)
                .map { it.groupValues[1] }
        }.toSet() - setOf("role_added", "role_removed", "also_changed")
        assertEquals(emptySet<String>(), titles.map { "title.$it" }.toSet() - german.keys)
        val settings = listOf("TicketPanelCommand.kt", "TicketSettingsCommand.kt")
            .flatMap { file -> Regex("\"(\\w+)\"\\.takeIf").findAll(source.getValue(file)).map { "setting.${it.groupValues[1]}" } }
        assertEquals(20, settings.size)
        assertEquals(emptySet<String>(), settings.toSet() - german.keys)
    }

    @Test
    fun `every enum value has a text`() {
        val keys = ModerationAction.entries.map { "title.action_${it.name.lowercase()}" } +
            LogMessages.PunishmentEvent.entries.map { "title.punishment_${it.name.lowercase()}" } +
            LogMessages.TicketEvent.entries.map { "title.ticket_${it.name.lowercase()}" } +
            FeedbackStatus.entries.map { "feedback_status.${it.name.lowercase()}" }
        assertEquals(emptyList<String>(), keys - german.keys)
    }

    @Test
    fun `the language is stored and used for new messages`() = runBlocking<Unit> {
        val db = testDb()
        val service = LanguageService(db, PersistenceService(db))
        assertTrue("Anzahl" in LogMessages.of(GUILD).dropped(1).toData().toString())
        service.setLanguage(GUILD, BotLanguage.ENGLISH)
        assertTrue("Count" in LogMessages.of(GUILD).dropped(1).toData().toString())
        assertEquals("1 d 1 min", LogMessages.of(GUILD).duration(1441))

        // As after a restart.
        Texts.forget(GUILD)
        LanguageService(db, PersistenceService(db))
        assertEquals(BotLanguage.ENGLISH, Texts.languageOf(GUILD))
        db.doTransaction { Guild.findById(GUILD)?.delete() }
    }

    @Test
    fun `a choice comes before the preferred language of a community server`() = runBlocking<Unit> {
        val db = testDb()
        val service = LanguageService(db, PersistenceService(db))
        fun server(locale: DiscordLocale, vararg features: String) = mockk<JDAGuild> {
            every { idLong } returns GUILD
            every { this@mockk.locale } returns locale
            every { this@mockk.features } returns features.toSet()
        }
        fun update(guild: JDAGuild) = LanguageListener().onReady(mockk { every { this@mockk.guild } returns guild })

        // Without the community features Discord always says English.
        update(server(DiscordLocale.ENGLISH_US))
        assertEquals(BotLanguage.GERMAN, Texts.languageOf(GUILD))
        for (locale in listOf(DiscordLocale.ENGLISH_US, DiscordLocale.ENGLISH_UK, DiscordLocale.FRENCH)) {
            update(server(locale, "COMMUNITY"))
            assertEquals(BotLanguage.ENGLISH, Texts.languageOf(GUILD))
        }
        service.setLanguage(GUILD, BotLanguage.GERMAN)
        assertEquals(BotLanguage.GERMAN, Texts.languageOf(GUILD))
        service.setLanguage(GUILD, null)
        assertEquals(BotLanguage.ENGLISH, Texts.languageOf(GUILD))
        update(server(DiscordLocale.GERMAN, "COMMUNITY"))
        assertEquals(BotLanguage.GERMAN, Texts.languageOf(GUILD))
        db.doTransaction { Guild.findById(GUILD)?.delete() }
    }

    @Test
    fun `values are not searched for placeholders`() {
        val text = Texts.of(BotLanguage.GERMAN)["ticket.assigned", "user" to "{target} $1", "target" to "b"]
        assertEquals("{target} $1 hat das Ticket b zugewiesen.", text)
    }

    private companion object {
        // Not used by other tests, as the languages are shared.
        const val GUILD = 987_654L
    }
}
