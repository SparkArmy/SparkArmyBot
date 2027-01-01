package de.sparkarmy.service.clean

import de.sparkarmy.data.DBContext
import de.sparkarmy.database.entity.CleanScheduleEntity
import de.sparkarmy.database.table.ArchivedChannels
import de.sparkarmy.database.table.CleanSchedules
import de.sparkarmy.database.table.FeedbackChannels
import de.sparkarmy.database.table.GuildLogChannels
import de.sparkarmy.database.table.HoneypotConfigs
import de.sparkarmy.database.table.PunishmentConfigs
import de.sparkarmy.database.table.TicketPanels
import de.sparkarmy.database.table.Tickets
import de.sparkarmy.database.table.WordFilterConfigs
import io.github.freya022.botcommands.api.core.service.annotations.BService
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.jdbc.selectAll

/** Added: stores which channels are emptied regularly. */
@BService
class CleanService(private val dbContext: DBContext) {

    data class Schedule(val id: Long, val guildId: Long, val channelId: Long, val intervalDays: Int, val nextAt: Long)

    /** Each channel has only one schedule, a second one replaces it. */
    suspend fun save(guildId: Long, channelId: Long, intervalDays: Int, nextAt: Long): Schedule = dbContext.doTransaction {
        val row = CleanScheduleEntity.find { CleanSchedules.channelId eq channelId }.firstOrNull()
            ?: CleanScheduleEntity.new {
                this.guildId = guildId
                this.channelId = channelId
                this.intervalDays = intervalDays
                this.nextAt = nextAt
            }
        row.intervalDays = intervalDays
        row.nextAt = nextAt
        row.flush()
        row.toDto()
    }

    suspend fun list(guildId: Long): List<Schedule> = dbContext.doTransaction {
        CleanScheduleEntity.find { CleanSchedules.guildId eq guildId }.map { it.toDto() }.sortedBy { it.id }
    }

    suspend fun findDue(now: Long): List<Schedule> = dbContext.doTransaction {
        CleanScheduleEntity.find { CleanSchedules.nextAt lessEq now }.map { it.toDto() }.sortedBy { it.nextAt }
    }

    suspend fun exists(id: Long): Boolean = dbContext.doTransaction { CleanScheduleEntity.findById(id) != null }

    suspend fun setNext(id: Long, nextAt: Long) = dbContext.doTransaction {
        CleanScheduleEntity.findById(id)?.nextAt = nextAt
    }

    /** Returns what was removed, or null if this server has no such schedule. */
    suspend fun remove(id: Long, guildId: Long): Schedule? = dbContext.doTransaction {
        CleanScheduleEntity.findById(id)?.takeIf { it.guildId == guildId }?.let { row -> row.toDto().also { row.delete() } }
    }

    suspend fun removeChannel(channelId: Long) = dbContext.doTransaction {
        CleanScheduleEntity.find { CleanSchedules.channelId eq channelId }.forEach { it.delete() }
    }

    /**
     * Whether the bot uses [channelId] for something which must not disappear regularly: logs, reports,
     * appeals, tickets, feedback, catch zones, and archived channels.
     */
    suspend fun isProtected(guildId: Long, channelId: Long): Boolean = dbContext.doTransaction {
        listOf(
            GuildLogChannels to ((GuildLogChannels.guildId eq guildId) and (GuildLogChannels.channelId eq channelId)),
            WordFilterConfigs to (WordFilterConfigs.alertChannelId eq channelId),
            PunishmentConfigs to (PunishmentConfigs.appealChannelId eq channelId),
            Tickets to (Tickets.channelId eq channelId),
            TicketPanels to (TicketPanels.teamChannelId eq channelId),
            FeedbackChannels to (FeedbackChannels.channelId eq channelId),
            HoneypotConfigs to (HoneypotConfigs.channelId eq channelId),
            ArchivedChannels to (ArchivedChannels.channelId eq channelId)
        ).any { (table, condition) -> !table.selectAll().where { condition }.limit(1).empty() }
    }

    private fun CleanScheduleEntity.toDto() = Schedule(id.value, guildId, channelId, intervalDays, nextAt)
}
