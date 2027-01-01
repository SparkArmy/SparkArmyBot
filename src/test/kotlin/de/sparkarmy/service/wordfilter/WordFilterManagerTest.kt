package de.sparkarmy.service.wordfilter

import de.sparkarmy.service.logging.LogMessageSender
import de.sparkarmy.service.logging.LoggingService
import de.sparkarmy.service.persistence.PersistenceService
import de.sparkarmy.service.wordfilter.WordFilterManager.Result
import de.sparkarmy.testDb
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import net.dv8tion.jda.api.Permission
import net.dv8tion.jda.api.entities.Guild
import net.dv8tion.jda.api.entities.Role
import net.dv8tion.jda.api.entities.automod.AutoModResponse
import net.dv8tion.jda.api.entities.automod.AutoModRule
import net.dv8tion.jda.api.entities.automod.AutoModTriggerType
import net.dv8tion.jda.api.entities.automod.build.AutoModRuleData
import net.dv8tion.jda.api.entities.automod.build.TriggerConfig
import net.dv8tion.jda.api.exceptions.ErrorResponseException
import net.dv8tion.jda.api.managers.AutoModRuleManager
import net.dv8tion.jda.api.requests.ErrorResponse
import net.dv8tion.jda.api.requests.restaction.AuditableRestAction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

/** Added: the word filter against a server which remembers its AutoMod rules. */
class WordFilterManagerTest {

    private class Rule(
        val id: Long, val name: String, val creator: Long,
        var words: List<String>, var patterns: List<String> = emptyList(), var allowed: List<String> = emptyList(),
        var actions: List<AutoModResponse> = listOf(AutoModResponse.blockMessage("own text")),
        var roles: List<Role> = emptyList(), var enabled: Boolean = true
    )

    private val db = testDb()
    private val service = WordFilterService(db)
    private val manager = WordFilterManager(service, PersistenceService(db), LoggingService(db), LogMessageSender())

    private val rules = mutableListOf<Rule>()
    private var permissions = setOf(Permission.MANAGE_SERVER, Permission.MODERATE_MEMBERS)
    private var error: Throwable? = null
    private var nextId = 100L

    private val role = mockk<Role> {
        every { idLong } returns ROLE
        every { id } returns ROLE.toString()
    }
    private val guild = mockk<Guild> {
        every { idLong } returns GUILD
        every { selfMember.idLong } returns SELF
        every { selfMember.hasPermission(*anyVararg<Permission>()) } answers {
            firstArg<Array<Permission>>().all { it in permissions }
        }
        every { getRoleById(any<Long>()) } answers { role.takeIf { firstArg<Long>() == ROLE } }
        every { retrieveAutoModRules() } answers {
            mockk { every { submit(any()) } returns CompletableFuture.completedFuture(rules.map { view(it) }) }
        }
        every { createAutoModRule(any()) } answers {
            val data = firstArg<AutoModRuleData>().toData()
            val (words, patterns, allowed) = read(data.getObject("trigger_metadata"))
            val actions = data.getArray("actions")
            action {
                Rule(nextId++, data.getString("name"), SELF, words, patterns, allowed, List(actions.length()) {
                    when (actions.getObject(it).getInt("type")) {
                        1 -> AutoModResponse.blockMessage()
                        else -> AutoModResponse.timeoutMember(java.time.Duration.ofSeconds(600))
                    }
                }).also { rules += it }.let { view(it) }
            }
        }
        every { modifyAutoModRuleById(any<Long>()) } answers { change(rules.first { it.id == firstArg<Long>() }) }
        every { deleteAutoModRuleById(any<Long>()) } answers {
            val id = firstArg<Long>()
            action { rules.removeIf { it.id == id }; null }
        }
    }

    private fun <T> action(run: () -> T): AuditableRestAction<T> = mockk {
        every { submit(any()) } answers { finish(run) }
    }

    private fun <T> finish(run: () -> T): CompletableFuture<T> =
        error?.let { CompletableFuture.failedFuture(it) } ?: CompletableFuture.completedFuture(run())

    private fun read(trigger: net.dv8tion.jda.api.utils.data.DataObject) =
        listOf("keyword_filter", "regex_patterns", "allow_list").map { key ->
            trigger.getArray(key).let { array -> List(array.length()) { array.getString(it) } }
        }

    private fun view(rule: Rule) = mockk<AutoModRule> {
        every { idLong } returns rule.id
        every { name } returns rule.name
        every { creatorIdLong } returns rule.creator
        every { triggerType } returns AutoModTriggerType.KEYWORD
        every { filteredKeywords } returns rule.words
        every { filteredRegex } returns rule.patterns
        every { allowlist } returns rule.allowed
        every { actions } returns rule.actions
        every { exemptRoles } returns rule.roles
        every { exemptChannels } returns emptyList()
        every { isEnabled } returns rule.enabled
    }

    // What is requested only takes effect with submit, as in Discord.
    private fun change(rule: Rule) = mockk<AutoModRuleManager> {
        val changes = mutableListOf<() -> Unit>()
        val self = this
        every { setTriggerConfig(any()) } answers {
            val (words, patterns, allowed) = read(firstArg<TriggerConfig>().toData())
            changes += { rule.words = words; rule.patterns = patterns; rule.allowed = allowed }
            self
        }
        every { setResponses(any<Collection<AutoModResponse>>()) } answers {
            val value = firstArg<Collection<AutoModResponse>>().toList()
            changes += { rule.actions = value }
            self
        }
        every { setExemptRoles(any<Collection<Role>>()) } answers {
            val value = firstArg<Collection<Role>>().toList()
            changes += { rule.roles = value }
            self
        }
        every { setExemptChannels(any<Collection<net.dv8tion.jda.api.entities.channel.middleman.GuildChannel>>()) } returns self
        every { setEnabled(any()) } answers {
            val value = firstArg<Boolean>()
            changes += { rule.enabled = value }
            self
        }
        every { submit(any()) } answers { finish<Void?> { changes.forEach { it() }; null } }
    }

    private suspend fun add(entry: String, isPattern: Boolean = false) = manager.add(guild, entry, isPattern, 9L)
    private suspend fun remove(entry: String, isPattern: Boolean = false) = manager.remove(guild, entry, isPattern, 9L)

    @Test
    fun `words and patterns share one rule, others are left alone`() = runBlocking<Unit> {
        val foreign = Rule(1, "Admins", 9L, listOf("foreign")).also { rules += it }

        assertEquals(Result.ADDED, add(" bad "))
        assertEquals(Result.ADDED, add("b[a4]d", isPattern = true))
        assertEquals(Result.EXISTS, add("BAD"))
        assertEquals(Result.EXISTS, add("b[a4]d", isPattern = true))

        assertEquals(2, rules.size)
        assertEquals(listOf("bad") to listOf("b[a4]d"), rules[1].words to rules[1].patterns)
        assertEquals(listOf(AutoModResponse.Type.BLOCK_MESSAGE), rules[1].actions.map { it.type })

        assertEquals(Result.NOT_FOUND, remove("foreign"))
        assertEquals(Result.NOT_FOUND, remove("bad", isPattern = true))
        assertEquals(Result.REMOVED, remove("Bad"))
        // Discord does not accept an empty rule.
        assertEquals(Result.REMOVED, remove("b[a4]d", isPattern = true))
        assertEquals(listOf(foreign), rules)
        assertEquals(Result.ADDED, add("bad"))
    }

    @Test
    fun `simultaneous changes do not undo each other`() = runBlocking<Unit> {
        List(20) { async(kotlinx.coroutines.Dispatchers.Default) { add("word$it") } }.awaitAll()
        assertEquals(1, rules.size)
        assertEquals(20, rules[0].words.size)
    }

    @Test
    fun `entries beyond the limits of Discord are refused`() = runBlocking<Unit> {
        listOf("", "  ", "*", "* *").forEach { assertEquals(Result.EMPTY, add(it)) }
        assertEquals(Result.WORD_TOO_LONG, add("a".repeat(61)))
        assertEquals(Result.PATTERN_TOO_LONG, add("a".repeat(261), isPattern = true))
        assertEquals(Result.ADDED, add("a".repeat(60)))

        rules[0].words = List(1000) { "w$it" }
        rules[0].patterns = List(10) { "p$it" }
        assertEquals(Result.TOO_MANY_WORDS, add("x"))
        assertEquals(Result.TOO_MANY_PATTERNS, add("x", isPattern = true))

        rules.clear()
        repeat(6) { rules += Rule(it + 1L, "Admins", 9L, listOf("a")) }
        assertEquals(Result.TOO_MANY_RULES, add("x"))
    }

    @Test
    fun `a pattern Discord rejects is reported as such`() = runBlocking<Unit> {
        error = mockk<ErrorResponseException>(relaxed = true) { every { errorResponse } returns ErrorResponse.INVALID_FORM_BODY }
        assertEquals(Result.INVALID_PATTERN, add("(", isPattern = true))
        assertEquals(Result.FAILED, add("word"))
        assertNull(service.get(GUILD))
    }

    @Test
    fun `names the missing permission`() = runBlocking<Unit> {
        permissions = emptySet()
        assertEquals(Result.NEEDS_MANAGE_SERVER, add("bad"))
        assertEquals(Result.NEEDS_MANAGE_SERVER, manager.state(guild).second)
        permissions = setOf(Permission.MANAGE_SERVER)
        assertEquals(Result.NEEDS_TIMEOUT, manager.configure(guild, 9L) { it.copy(timeoutSeconds = 600) })
        assertNull(service.get(GUILD))
    }

    @Test
    fun `settings made before the first word are used and survive the last one`() = runBlocking<Unit> {
        assertEquals(Result.SAVED, manager.configure(guild, 9L) { it.copy(timeoutSeconds = 600) })
        assertTrue(rules.isEmpty())
        add("bad")
        assertEquals(
            setOf(AutoModResponse.Type.BLOCK_MESSAGE, AutoModResponse.Type.TIMEOUT), rules[0].actions.map { it.type }.toSet()
        )
        remove("bad")
        assertEquals(600, manager.state(guild).first!!.settings.timeoutSeconds)
    }

    @Test
    fun `changes made by hand are kept`() = runBlocking<Unit> {
        add("bad")
        val own = AutoModResponse.blockMessage("own text")
        rules[0].apply { words = listOf("bad", "by hand"); allowed = listOf("fine"); roles = listOf(role); actions = listOf(own) }

        add("worse")
        assertEquals(listOf("by hand", "bad", "worse").toSet(), rules[0].words.toSet())
        assertEquals(listOf("fine"), rules[0].allowed)

        manager.configure(guild, 9L) { it.copy(timeoutSeconds = 600) }
        assertEquals(listOf(role), rules[0].roles)
        assertTrue(own in rules[0].actions)
    }

    @Test
    fun `a rule deleted by hand is created again and that is pointed out`() = runBlocking<Unit> {
        add("bad")
        rules.clear()
        // Settings changed in between do not hide it.
        manager.configure(guild, 9L) { it.copy(exemptRoleIds = listOf(ROLE)) }
        assertEquals(Result.ADDED_TO_NEW_RULE, add("new"))
        assertEquals(Result.ADDED, add("next"))
    }

    @Test
    fun `turning the feature off and on keeps the words`() = runBlocking<Unit> {
        // Never used, so there is no request.
        assertNull(manager.setActive(guild, true))
        verify(exactly = 0) { guild.retrieveAutoModRules() }

        add("bad")
        assertNull(manager.setActive(guild, false))
        assertEquals(false, manager.state(guild).first!!.active)
        assertNull(manager.setActive(guild, true))
        assertEquals(true to listOf("bad"), rules[0].enabled to rules[0].words)

        permissions = emptySet()
        assertEquals(Result.NEEDS_MANAGE_SERVER, manager.setActive(guild, false))
    }

    @Test
    fun `finds its rule again without a stored id`() = runBlocking<Unit> {
        rules += Rule(5, WordFilterManager.RULE_NAME, 9L, listOf("same name, but of an admin"))
        rules += Rule(6, WordFilterManager.RULE_NAME, SELF, listOf("old"))
        assertEquals(Result.ADDED, add("new"))
        assertEquals(setOf("old", "new"), rules[1].words.toSet())
        assertEquals(6L, service.get(GUILD)!!.ruleId)
    }

    private companion object {
        const val GUILD = 1L
        const val SELF = 2L
        const val ROLE = 3L
    }
}
