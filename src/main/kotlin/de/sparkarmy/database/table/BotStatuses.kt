package de.sparkarmy.database.table

import de.sparkarmy.model.BotActivity
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.charLength
import org.jetbrains.exposed.v1.core.dao.id.IdTable

object BotStatuses : IdTable<Long>("table_bot_status") {
    // Changed: the database numbers new entries, see V0.11.1.0.
    override val id = long("pk_bts_id").autoIncrement().entityId()
    val status = varchar("bts_status", 128).check { it.charLength().between(1, 128) }
    val activity = enumeration<BotActivity>("bts_activity").clientDefault { BotActivity.CUSTOM }
    val url = varchar("bts_url", 10000).nullable()
}