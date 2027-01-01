package de.sparkarmy.service.wordfilter

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.WordFilterConfigEntity
import de.sparkarmy.database.table.WordFilterConfigs
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.eq

/**
 * Added: stores which AutoMod rule belongs to the bot, and its settings. These are needed while there
 * is no rule, as Discord does not accept one without words.
 */
@BService
class WordFilterService(private val dbContext: DBContext) {

    /** @property timeoutSeconds 0 for none */
    data class Settings(
        val alertChannelId: Long? = null,
        val timeoutSeconds: Long = 0,
        val exemptRoleIds: List<Long> = emptyList(),
        val exemptChannelIds: List<Long> = emptyList()
    )

    data class Config(val ruleId: Long?, val settings: Settings)

    suspend fun get(guildId: Long): Config? = dbContext.doTransaction {
        row(guildId)?.let {
            Config(
                it.ruleId,
                Settings(it.alertChannelId, it.timeoutSeconds, read(it.exemptRoleIds), read(it.exemptChannelIds))
            )
        }
    }

    suspend fun save(guildId: Long, config: Config) = dbContext.doTransaction {
        val row = row(guildId)
        if (row != null) row.fill(config)
        else WordFilterConfigEntity.new {
            this.guildId = guildId
            fill(config)
        }
        Unit
    }

    private fun WordFilterConfigEntity.fill(config: Config) {
        ruleId = config.ruleId
        alertChannelId = config.settings.alertChannelId
        timeoutSeconds = config.settings.timeoutSeconds
        exemptRoleIds = config.settings.exemptRoleIds.joinToString(",")
        exemptChannelIds = config.settings.exemptChannelIds.joinToString(",")
    }

    private fun row(guildId: Long) =
        WordFilterConfigEntity.find { WordFilterConfigs.guildId eq guildId }.firstOrNull()

    private fun read(ids: String): List<Long> = ids.split(',').mapNotNull { it.toLongOrNull() }
}
