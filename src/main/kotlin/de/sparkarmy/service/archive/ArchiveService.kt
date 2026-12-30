package de.sparkarmy.service.archive

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.ArchiveConfigEntity
import de.sparkarmy.database.entity.ArchivedChannelEntity
import de.sparkarmy.database.table.ArchiveConfigs
import de.sparkarmy.database.table.ArchivedChannels
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.eq

/** Added: stores the archive category and how archived channels were before. */
@BService
class ArchiveService(private val dbContext: DBContext) {

    /** Former write permissions of the role or member [id]. */
    data class SavedOverride(val id: Long, val allow: Long, val deny: Long)

    data class Archived(val guildId: Long, val channelId: Long, val categoryId: Long?, val overrides: List<SavedOverride>)

    suspend fun setCategory(guildId: Long, categoryId: Long) = dbContext.doTransaction {
        val row = ArchiveConfigEntity.find { ArchiveConfigs.guildId eq guildId }.firstOrNull()
        if (row != null) row.categoryId = categoryId
        else ArchiveConfigEntity.new {
            this.guildId = guildId
            this.categoryId = categoryId
        }
    }

    suspend fun getCategory(guildId: Long): Long? = dbContext.doTransaction {
        ArchiveConfigEntity.find { ArchiveConfigs.guildId eq guildId }.firstOrNull()?.categoryId
    }

    suspend fun save(archived: Archived) = dbContext.doTransaction {
        ArchivedChannelEntity.new {
            guildId = archived.guildId
            channelId = archived.channelId
            categoryId = archived.categoryId
            overrides = write(archived.overrides)
        }
    }

    suspend fun find(channelId: Long): Archived? = dbContext.doTransaction {
        row(channelId)?.let { Archived(it.guildId, it.channelId, it.categoryId, read(it.overrides)) }
    }

    suspend fun delete(channelId: Long) = dbContext.doTransaction { row(channelId)?.delete() }

    private fun row(channelId: Long) =
        ArchivedChannelEntity.find { ArchivedChannels.channelId eq channelId }.firstOrNull()

    companion object {
        internal fun write(overrides: List<SavedOverride>) = overrides.joinToString(",") { "${it.id}:${it.allow}:${it.deny}" }

        internal fun read(text: String): List<SavedOverride> = text.split(',').filter { it.isNotEmpty() }.map {
            val [id, allow, deny] = it.split(':').map(String::toLong)
            SavedOverride(id, allow, deny)
        }
    }
}
