package de.sparkarmy.jda.interaction

import de.sparkarmy.jda.interaction.resolver.EnumResolvers
import io.github.freya022.botcommands.api.parameters.resolvers.SlashParameterResolver
import io.mockk.mockk
import net.dv8tion.jda.api.interactions.DiscordLocale
import net.dv8tion.jda.api.interactions.commands.OptionType
import net.dv8tion.jda.api.interactions.commands.build.Commands
import net.dv8tion.jda.api.interactions.commands.build.OptionData
import net.dv8tion.jda.api.interactions.commands.build.SubcommandData
import net.dv8tion.jda.api.utils.data.DataObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Added: the German texts of the commands. Discord silently shows the English ones if a key is wrong,
 * so JDA itself creates the keys here, for the commands found in the source code.
 */
class CommandLocalizationTest {

    private class Option(val name: String, var hasText: Boolean = false, var hasChoices: Boolean = false)
    private class Command(val name: String, var hasText: Boolean = false, val options: MutableList<Option> = mutableListOf())

    private val german = texts("Commands_de.json")

    /** Of commands and options without one in the code. */
    private val english = texts("Commands.json")

    private fun texts(file: String): Map<String, String> = buildMap {
        fun add(prefix: String, values: Map<*, *>) {
            for ((key, value) in values) if (value is Map<*, *>) add("$prefix$key.", value) else put("$prefix$key", value.toString())
        }
        add("", DataObject.fromJson(File("src/main/resources/bc_localization/$file").readText()).toMap())
    }

    /** Top level commands come without, subcommands with a space in their name. */
    private fun commands(): List<Command> = File("src/main/kotlin/de/sparkarmy/jda/interaction/slash").walk()
        .filter { it.name.endsWith("Command.kt") }.flatMap { commands(it.readText()) }.toList()

    private fun commands(source: String): List<Command> {
        val token = Regex(
            "(ofSubcommands|slashCommand|subcommand|option)\\(\"([^\"]+)\"|fun SlashSubcommandBuilder\\.(\\w+)\\(" +
                "|(?<![.\\w])(\\w+Options?)\\(|(\\bdescription = )|(usePredefinedChoices = true)|(\\n    suspend fun )"
        )
        val helpers = HashMap<String, Command>()
        val calls = ArrayList<Pair<Command, Pair<Int, String>>>()
        val result = ArrayList<Command>()
        var root = ""
        var current: Command? = null
        for (match in token.findAll(source)) {
            val (kind, name, helper, call, text, choices, end) = match.destructured
            val option = current?.options?.lastOrNull()
            when {
                end.isNotEmpty() -> current = null
                helper.isNotEmpty() -> current = Command(helper).also { helpers[helper] = it }
                kind == "ofSubcommands" || kind == "slashCommand" -> {
                    root = name
                    current = Command(name).also { result += it }
                }
                kind == "subcommand" -> current = Command("$root $name").also { result += it }
                current == null -> Unit
                kind == "option" -> current.options += Option(name.replace(Regex("[A-Z]")) { "_" + it.value.lowercase() })
                call.isNotEmpty() && call != "customOption" -> calls += current to (current.options.size to call)
                text.isNotEmpty() -> if (option == null) current.hasText = true else option.hasText = true
                choices.isNotEmpty() -> option!!.hasChoices = true
            }
        }
        // From the last one, so the positions stay valid.
        for ((command, call) in calls.asReversed()) command.options.addAll(call.first, helpers.getValue(call.second).options)
        return result
    }

    private val choices: Map<String, SlashParameterResolver<*, *>> = with(EnumResolvers) {
        mapOf(
            "bot-status add type" to botActivityResolver(),
            "language language" to languageChoiceResolver(),
            "feedback-channel set category" to feedbackCategoryResolver(),
            "feedback-channel remove category" to feedbackCategoryResolver(),
            "feedback category" to feedbackCategoryResolver(),
            "catch-zone create action" to honeypotActionResolver(),
            "catch-zone edit action" to honeypotActionResolver(),
            "logging set-channel type" to logChannelTypeResolver(),
            "logging remove type" to logChannelTypeResolver(),
            "notification create platform" to notificationPlatformResolver(),
            "punishment forgive type" to moderationActionResolver(),
            "ticket-panel create mode" to ticketModeResolver(),
            "ticket-panel edit mode" to ticketModeResolver(),
            "ticket-panel multi-create layout" to multiPanelLayoutResolver(),
            "ticket-panel multi-edit layout" to multiPanelLayoutResolver(),
            "ticket-settings general color" to ticketColorResolver()
        ).mapValues { it.value as SlashParameterResolver<*, *> }
    }

    private fun options(command: Command) = command.options.map { option ->
        OptionData(OptionType.STRING, option.name, "x").also { data ->
            if (option.hasChoices) data.addChoices(choices.getValue("${command.name} ${option.name}").getPredefinedChoices(mockk()))
        }
    }

    @Test
    fun `every command, option and choice has a German text Discord accepts`() {
        val commands = commands()
        assertTrue(commands.size > 50) { "Only found ${commands.map { it.name }}" }
        assertEquals(
            choices.keys,
            commands.flatMap { command -> command.options.filter { it.hasChoices }.map { "${command.name} ${it.name}" } }.toSet()
        )

        val wanted = LinkedHashSet<String>()
        val data = commands.filter { ' ' !in it.name }.map { root ->
            val slash = Commands.slash(root.name, "x").addOptions(options(root))
            commands.filter { it.name.startsWith(root.name + " ") }.forEach {
                slash.addSubcommands(SubcommandData(it.name.substringAfter(' '), "x").addOptions(options(it)))
            }
            slash
        } + Commands.message("Create ticket")
        for (command in data) {
            command.setLocalizationFunction { key ->
                // Names of commands and options stay as they are, the texts of the bot mention them.
                if (key.endsWith(".description") || ".choices." in key || key == "create_ticket.name") wanted += key
                german[key]?.let { mapOf(DiscordLocale.GERMAN to it) }.orEmpty()
            }
            command.toData()
        }
        assertEquals(emptySet<String>(), wanted - german.keys) { "Without a German text" }
        assertEquals(emptySet<String>(), german.keys - wanted) { "Of no use" }
        for ((key, text) in german + english) {
            assertTrue(text.length in 1..100, key)
            // Nothing is filled in here, BotCommands would fail.
            assertTrue('{' !in text, key)
        }
    }

    @Test
    fun `every command and option has an English text`() {
        // Discord does not show the one of commands with subcommands.
        val commands = commands().let { all -> all.filterNot { root -> all.any { it.name.startsWith(root.name + " ") } } }
        val missing = commands.flatMap { command ->
            val key = command.name.replace(' ', '.')
            listOfNotNull("$key.description".takeUnless { command.hasText }) +
                command.options.filterNot { it.hasText }.map { "$key.options.${it.name}.description" }
        }.toSet()
        assertEquals(missing, english.keys)
    }
}
