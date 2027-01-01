package de.sparkarmy.database.table

import de.sparkarmy.data.bitField
import de.sparkarmy.model.GuildFeature
import de.sparkarmy.model.GuildFlag
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.charLength
import org.jetbrains.exposed.v1.core.dao.id.IdTable

object Guilds: IdTable<Long>("table_guild") {
    override val id     = long("pk_gld_id").entityId()
    val guildName       = text("gld_name").check{it.charLength().between(2,100)}
    val guildIcon       = text("gld_icon").nullable()
    val guildOwnerId    = long("gld_owner_id")
    val guildFlags      = short("gld_flags").clientDefault { 0 }.bitField<Short, GuildFlag>()
    val features        = integer("gld_features").bitField<Int, GuildFeature>().nullable()
    // Added: when the bot left the server, null while it is a member.
    val leftAt          = long("gld_left_at").nullable()
    // Added: BotLanguage ordinal, null if it is chosen automatically. See V0.11.5.0.
    val language        = integer("gld_language").nullable()

    override val primaryKey = PrimaryKey(id, name = "table_guild_id_pk")
}