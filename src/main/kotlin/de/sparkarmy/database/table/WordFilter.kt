package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** Table: table_word_filter_config. Added, see V0.11.0.0 for the columns. */
object WordFilterConfigs : IdTable<Long>("table_word_filter_config") {
    override val id = long("pk_wfc_id").entityId().autoIncrement()

    val guildId = long("wfc_guild_id")
    val ruleId = long("wfc_rule_id").nullable()
    val alertChannelId = long("wfc_alert_channel_id").nullable()
    val timeoutSeconds = long("wfc_timeout_seconds").default(0)
    val exemptRoleIds = text("wfc_exempt_role_ids")
    val exemptChannelIds = text("wfc_exempt_channel_ids")
}
