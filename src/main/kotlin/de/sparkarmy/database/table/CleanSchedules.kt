package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** Table: table_clean_schedule. Added, see V0.12.0.0 for the columns. */
object CleanSchedules : IdTable<Long>("table_clean_schedule") {
    override val id = long("pk_cls_id").entityId().autoIncrement()

    val guildId = long("cls_guild_id")
    val channelId = long("cls_channel_id")
    val intervalDays = integer("cls_interval_days")
    val nextAt = long("cls_next_at")
}
