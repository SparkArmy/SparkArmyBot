package de.sparkarmy.database.table

import org.jetbrains.exposed.v1.core.dao.id.IdTable

/** Table: table_ticket_panel. Added, see V0.5.0.0 for the columns. */
object TicketPanels : IdTable<Long>("table_ticket_panel") {
    override val id = long("pk_tkp_id").entityId().autoIncrement()

    val guildId = long("tkp_guild_id")
    val channelId = long("tkp_channel_id")
    val messageId = long("tkp_message_id").nullable()
    val mode = integer("tkp_mode")
    val categoryId = long("tkp_category_id").nullable()
    val teamChannelId = long("tkp_team_channel_id").nullable()
    val teamRoleIds = text("tkp_team_role_ids")
    val title = varchar("tkp_title", 100)
    val description = varchar("tkp_description", 2000)
    val buttonLabel = varchar("tkp_button_label", 80)
    val welcome = varchar("tkp_welcome", 1000).nullable()
    val questions = text("tkp_questions").nullable()
    // Added: see V0.11.4.0.
    val buttonColor = integer("tkp_button_color").default(0)
    val emoji = varchar("tkp_emoji", 100).nullable()
    val maxOpen = integer("tkp_max_open").default(1)
    val allowedRoleIds = text("tkp_allowed_role_ids").default("")
    val deniedRoleIds = text("tkp_denied_role_ids").default("")
    val closeOnLeave = bool("tkp_close_on_leave").default(false)
    val closeAfterDays = integer("tkp_close_after_days").default(0)
    val rating = bool("tkp_rating").default(false)
    val supportHours = varchar("tkp_support_hours", 500).nullable()
    val timezone = varchar("tkp_timezone", 50).default("Europe/Berlin")
    val blockOutsideHours = bool("tkp_block_outside_hours").default(false)
    // Added: see V0.11.6.0.
    val accentColor = integer("tkp_accent_color").nullable()
    val imageUrl = varchar("tkp_image_url", 2048).nullable()
    val nameScheme = varchar("tkp_name_scheme", 100).nullable()
}

/** Table: table_ticket_multi_panel. Added, see V0.11.3.0 for the columns. */
object TicketMultiPanels : IdTable<Long>("table_ticket_multi_panel") {
    override val id = long("pk_tkm_id").entityId().autoIncrement()

    val guildId = long("tkm_guild_id")
    val channelId = long("tkm_channel_id")
    val messageId = long("tkm_message_id").nullable()
    val title = varchar("tkm_title", 100)
    val description = varchar("tkm_description", 2000)
    val dropdown = bool("tkm_dropdown").default(false)
    // Added: see V0.12.1.0.
    val layout = integer("tkm_layout").default(0)
    val panelIds = text("tkm_panel_ids")
    // Added: see V0.11.6.0.
    val accentColor = integer("tkm_accent_color").nullable()
    val imageUrl = varchar("tkm_image_url", 2048).nullable()
}

/** Table: table_ticket. Added, see V0.5.0.0 for the columns. */
object Tickets : IdTable<Long>("table_ticket") {
    override val id = long("pk_tkt_id").entityId().autoIncrement()

    val guildId = long("tkt_guild_id")
    val panelId = long("tkt_panel_id").nullable()
    val panelTitle = varchar("tkt_panel_title", 100)
    val teamRoleIds = text("tkt_team_role_ids")
    val mode = integer("tkt_mode")
    val parentId = long("tkt_parent_id")
    val channelId = long("tkt_channel_id").nullable()
    val openerId = long("tkt_opener_id").nullable()
    val handlerId = long("tkt_handler_id").nullable()
    val openedAt = long("tkt_opened_at")
    val closedAt = long("tkt_closed_at").nullable()
    val closedBy = long("tkt_closed_by").nullable()
    val closeReason = varchar("tkt_close_reason", 500).nullable()
    // Added: see V0.11.4.0.
    val warningMessageId = long("tkt_warning_message_id").nullable()
    val rating = integer("tkt_rating").nullable()
}
