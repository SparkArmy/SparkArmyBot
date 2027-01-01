package de.sparkarmy

import de.sparkarmy.config.Environment
import io.github.freya022.botcommands.api.core.BotCommands
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import net.dv8tion.jda.api.interactions.DiscordLocale
import java.time.Duration
import kotlin.io.path.absolutePathString
import kotlin.system.exitProcess
import ch.qos.logback.classic.ClassicConstants as LogbackConstants

private val logger by lazy { KotlinLogging.logger {} }

private const val mainPackageName = "de.sparkarmy"

object Main {
    @JvmStatic
    fun main(args: Array<out String>) {
        try {
            System.setProperty(
                LogbackConstants.CONFIG_FILE_PROPERTY,
                Environment.logbackConfigPath.absolutePathString()
            )

            logger.info { "Loading logback configuration at ${Environment.logbackConfigPath.absolutePathString()}" }

            BotCommands.create {
                disableExceptionsInDMs = Environment.isDev

                addSearchPath(mainPackageName)

                localization {
                    responseBundles += "EventMessages"
                }

                applicationCommands {
//                    @OptIn(DevConfig::class)
//                    disableAutocompleteCache = Environment.isDev

                    // Changed: remembers the registered commands in the database instead of a file.
                    // In a container the folder for the file may be missing; BotCommands then sends all
                    // commands on every start, and refuses to start at all if the bot is verified.
                    databaseCache {
                        // Check command updates based on Discord's commands.
                        // This is only useful during development,
                        // as you can develop on multiple machines (but not simultaneously!).
                        // Using this in production is only going to waste API requests.
//                        @OptIn(DevConfig::class)
//                        checkOnline = Environment.isDev
                    }
                    // Changed: German only. The texts in the code are English, so everybody else sees those.
                    // Commands.json has the English ones of commands without a description in the code.
                    addLocalizations("Commands", DiscordLocale.GERMAN)

                    // Guilds in which `@Test` commands will be inserted
                    testGuildIds += 890674837461278730

                    // Add french (and root, for default descriptions) localization for application commands
                    //addLocalizations("Commands", DiscordLocale.FRENCH)
                }

                components {
                    // Enables usage of components
                    // This can be removed if you don't have a database,
                    // but you'll need to use raw JDA components
                    enable = true
                }

                eventManager {
                    setDefaultTimeout(Duration.ofSeconds(10))
                }

            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logger.error(e) { "Unable to start the bot" }
            exitProcess(1)
        }
    }
}

