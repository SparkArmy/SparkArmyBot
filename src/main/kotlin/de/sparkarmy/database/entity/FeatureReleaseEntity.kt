package de.sparkarmy.database.entity

import de.sparkarmy.database.table.FeatureReleases
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.dao.LongEntity
import org.jetbrains.exposed.v1.dao.LongEntityClass

/** Added: one change of the commands of a server through /features. */
class FeatureReleaseEntity(id: EntityID<Long>) : LongEntity(id) {
    companion object : LongEntityClass<FeatureReleaseEntity>(FeatureReleases)

    var guildId by FeatureReleases.guildId
    var releasedAt by FeatureReleases.releasedAt
}
