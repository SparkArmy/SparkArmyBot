package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** Table: table_feature_release. Added, see V0.8.0.0 for the columns. */
object FeatureReleases : IdTable<Long>("table_feature_release") {
    override val id = long("pk_ffr_id").entityId().autoIncrement()

    val guildId = long("ffr_guild_id")
    val releasedAt = long("ffr_released_at")
}
