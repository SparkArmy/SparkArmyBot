package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** Table: table_archive_config. Added, see V0.7.0.0 for the columns. */
object ArchiveConfigs : IdTable<Long>("table_archive_config") {
    override val id = long("pk_acf_id").entityId().autoIncrement()

    val guildId = long("acf_guild_id")
    val categoryId = long("acf_category_id")
}

/** Table: table_archived_channel. Added, see V0.7.0.0 for the columns. */
object ArchivedChannels : IdTable<Long>("table_archived_channel") {
    override val id = long("pk_ach_id").entityId().autoIncrement()

    val guildId = long("ach_guild_id")
    val channelId = long("ach_channel_id")
    val categoryId = long("ach_category_id").nullable()
    val overrides = text("ach_overrides")
}
