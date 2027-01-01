package de.sparkarmy.database.entity

import de.sparkarmy.database.table.CleanSchedules
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: a channel which is emptied regularly. */
class CleanScheduleEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<CleanScheduleEntity>(CleanSchedules)

    var guildId by CleanSchedules.guildId
    var channelId by CleanSchedules.channelId
    var intervalDays by CleanSchedules.intervalDays
    var nextAt by CleanSchedules.nextAt
}
