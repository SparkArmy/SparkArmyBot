package de.sparkarmy.database.table

import de.sparkarmy.model.LogChannelType
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.IdTable

/**
 * Table: table_guild_log_channel
 *
 * Optional, standalone feature mapping a guild to a log channel for notifications.
 * One row per (guild, type). GDPR-typed rows are used for deletion-request notifications.
 * UNIQUE constraint on (glc_guild_id, glc_type) defined in Flyway migration SQL.
 */
object GuildLogChannels : IdTable<Long>("table_guild_log_channel") {
    override val id = long("pk_glc_id").entityId().autoIncrement()

    val guildId = long("glc_guild_id")
    val channelId = long("glc_channel_id")
    val type = integer("glc_type").default(0)
}
