package de.sparkarmy.service.language

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.Guild
import de.sparkarmy.model.BotLanguage
import de.sparkarmy.service.persistence.PersistenceService
import io.github.freya022.botcommands.api.core.service.annotations.BService
import kotlinx.coroutines.runBlocking

/** Added: stores which language each server chose for the texts in [Texts]. */
@BService
class LanguageService(private val dbContext: DBContext, private val persistenceService: PersistenceService) {

    init {
        // Before the bot connects, otherwise the first messages could be in the wrong language.
        runBlocking { load() }
    }

    private suspend fun load() {
        val stored = dbContext.doTransaction { Guild.all().map { it.id.value to it.language } }
        for ((id, language) in stored) Texts.setChosen(id, language?.let { BotLanguage.entries[it] })
    }

    /** Null for the preferred language of a community server, or German for others. */
    suspend fun setLanguage(guildId: Long, language: BotLanguage?) {
        persistenceService.ensureGuild(guildId)
        dbContext.doTransaction { Guild.findById(guildId)?.language = language?.ordinal }
        Texts.setChosen(guildId, language)
    }
}
