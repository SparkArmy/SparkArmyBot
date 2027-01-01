package de.sparkarmy

import de.sparkarmy.data.DBContext
import de.sparkarmy.data.DatabaseSource
import de.sparkarmy.config.Config
import de.sparkarmy.config.Discord
import de.sparkarmy.config.Database as DbConfig
import org.jetbrains.exposed.v1.jdbc.Database
import java.sql.DriverManager

fun testDb(): DBContext {
    val url = "jdbc:h2:mem:test_${System.nanoTime()};DB_CLOSE_DELAY=-1"
    DriverManager.getConnection(url).use { conn ->
        conn.createStatement().use { stmt ->
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_guild_log_channel (
                    pk_glc_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    glc_guild_id BIGINT NOT NULL,
                    glc_channel_id BIGINT NOT NULL,
                    glc_type INTEGER NOT NULL DEFAULT 0,
                    -- Added: composite unique constraint as in V0.3.3.0.
                    UNIQUE (glc_guild_id, glc_type)
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_data_deletion_request (
                    pk_ddr_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    ddr_user_id BIGINT NOT NULL,
                    ddr_guild_id BIGINT,
                    ddr_status INTEGER NOT NULL DEFAULT 0,
                    ddr_requested_at BIGINT NOT NULL,
                    ddr_processed_at BIGINT,
                    ddr_processed_by BIGINT,
                    ddr_reason VARCHAR(512),
                    -- Added: log message with the buttons as in V0.3.5.0.
                    ddr_log_channel_id BIGINT,
                    ddr_log_message_id BIGINT
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_moderation_log (
                    pk_ml_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    ml_guild_id BIGINT NOT NULL,
                    ml_target_user_id BIGINT NOT NULL,
                    ml_executor_user_id BIGINT,
                    ml_source INTEGER NOT NULL DEFAULT 0,
                    ml_action_type INTEGER NOT NULL,
                    ml_role_id BIGINT,
                    ml_reason VARCHAR(1024),
                    ml_duration_minutes BIGINT,
                    ml_executed_at BIGINT NOT NULL,
                    ml_reverted_by BIGINT,
                    ml_reverted_at BIGINT,
                    ml_revert_reason VARCHAR(512),
                    -- Added: punishments as in V0.4.0.0.
                    ml_expires_at BIGINT,
                    ml_ended_at BIGINT,
                    ml_channel_id BIGINT,
                    ml_appealed_at BIGINT
                )
            """.trimIndent())
            // Added: reaction roles as in V0.2.0.0 to V0.2.5.2 and V0.5.1.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_reaction_role (
                    pk_rr_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    fk_rr_guild_id BIGINT NOT NULL,
                    rr_message_id BIGINT NOT NULL,
                    rr_channel_id BIGINT NOT NULL,
                    rr_role_id BIGINT NOT NULL,
                    rr_emoji VARCHAR(100),
                    rr_description VARCHAR(500),
                    rr_button_text VARCHAR(80),
                    rr_draft_group_id VARCHAR(255),
                    rr_status VARCHAR(50) NOT NULL DEFAULT 'DRAFT',
                    rr_label VARCHAR(100),
                    rr_is_configured BOOLEAN NOT NULL DEFAULT FALSE,
                    rr_source_message_id BIGINT,
                    rr_draft_channel_id BIGINT,
                    rr_draft_message_id BIGINT
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_reaction_role_target_channel (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    reaction_role_id BIGINT NOT NULL REFERENCES table_reaction_role (pk_rr_id) ON DELETE CASCADE,
                    channel_id BIGINT NOT NULL
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_reaction_role_published_message (
                    id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    reaction_role_id BIGINT NOT NULL REFERENCES table_reaction_role (pk_rr_id) ON DELETE CASCADE,
                    channel_id BIGINT NOT NULL,
                    message_id BIGINT NOT NULL
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_reaction_role_container (
                    pk_rrc_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    rrc_guild_id BIGINT NOT NULL,
                    rrc_message_id BIGINT UNIQUE,
                    rrc_draft_group_id VARCHAR(255),
                    rrc_title VARCHAR(200),
                    rrc_description VARCHAR(1000)
                )
            """.trimIndent())
            // Added: feedback and archive as in V0.7.0.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_feedback_channel (
                    pk_fbc_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    fbc_guild_id BIGINT NOT NULL,
                    fbc_category INTEGER NOT NULL,
                    fbc_channel_id BIGINT NOT NULL,
                    fbc_team_role_id BIGINT,
                    UNIQUE (fbc_guild_id, fbc_category)
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_feedback (
                    pk_fdb_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    fdb_guild_id BIGINT NOT NULL,
                    fdb_category INTEGER NOT NULL,
                    fdb_channel_id BIGINT,
                    fdb_message_id BIGINT,
                    fdb_author_id BIGINT,
                    fdb_title VARCHAR(100) NOT NULL,
                    fdb_text VARCHAR(2000) NOT NULL,
                    fdb_status INTEGER NOT NULL DEFAULT 0,
                    fdb_comment VARCHAR(500),
                    fdb_created_at BIGINT NOT NULL
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_feedback_vote (
                    pk_fbv_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    fbv_feedback_id BIGINT NOT NULL REFERENCES table_feedback (pk_fdb_id) ON DELETE CASCADE,
                    fbv_user_id BIGINT NOT NULL,
                    fbv_in_favor BOOLEAN NOT NULL,
                    UNIQUE (fbv_feedback_id, fbv_user_id)
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_archive_config (
                    pk_acf_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    acf_guild_id BIGINT NOT NULL UNIQUE,
                    acf_category_id BIGINT NOT NULL
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_archived_channel (
                    pk_ach_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    ach_guild_id BIGINT NOT NULL,
                    ach_channel_id BIGINT NOT NULL UNIQUE,
                    ach_category_id BIGINT,
                    ach_overrides TEXT NOT NULL
                )
            """.trimIndent())
            // Added: as in V0.12.0.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_clean_schedule (
                    pk_cls_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    cls_guild_id BIGINT NOT NULL,
                    cls_channel_id BIGINT NOT NULL UNIQUE,
                    cls_interval_days INTEGER NOT NULL,
                    cls_next_at BIGINT NOT NULL
                )
            """.trimIndent())
            // Added: word filter as in V0.11.0.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_word_filter_config (
                    pk_wfc_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    wfc_guild_id BIGINT NOT NULL UNIQUE,
                    wfc_rule_id BIGINT,
                    wfc_alert_channel_id BIGINT,
                    wfc_timeout_seconds BIGINT NOT NULL DEFAULT 0,
                    wfc_exempt_role_ids TEXT NOT NULL DEFAULT '',
                    wfc_exempt_channel_ids TEXT NOT NULL DEFAULT ''
                )
            """.trimIndent())
            // Added: notifications as in V0.6.0.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_notification (
                    pk_ntf_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    ntf_guild_id BIGINT NOT NULL,
                    ntf_platform INTEGER NOT NULL,
                    ntf_source_id VARCHAR(64) NOT NULL,
                    ntf_source_name VARCHAR(100) NOT NULL,
                    ntf_channel_id BIGINT NOT NULL,
                    ntf_role_id BIGINT,
                    ntf_text VARCHAR(1000),
                    ntf_created_at BIGINT NOT NULL
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_notification_post (
                    pk_ntp_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    ntp_notification_id BIGINT NOT NULL REFERENCES table_notification (pk_ntf_id) ON DELETE CASCADE,
                    ntp_content_id VARCHAR(64) NOT NULL,
                    ntp_title VARCHAR(200) NOT NULL,
                    ntp_url VARCHAR(200) NOT NULL,
                    ntp_channel_id BIGINT NOT NULL,
                    ntp_message_id BIGINT,
                    ntp_started_at BIGINT NOT NULL,
                    ntp_posted_at BIGINT NOT NULL,
                    ntp_ended_at BIGINT,
                    UNIQUE (ntp_notification_id, ntp_content_id)
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_youtube_subscription (
                    pk_yts_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    yts_channel_id VARCHAR(64) NOT NULL UNIQUE,
                    yts_token VARCHAR(64) NOT NULL,
                    yts_secret VARCHAR(64) NOT NULL,
                    yts_requested_at BIGINT NOT NULL,
                    yts_expires_at BIGINT
                )
            """.trimIndent())
            // Added: tickets as in V0.5.0.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_ticket_panel (
                    pk_tkp_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    tkp_guild_id BIGINT NOT NULL,
                    -- Added: as in V0.11.6.0.
                    tkp_accent_color INTEGER,
                    tkp_image_url VARCHAR(2048),
                    tkp_name_scheme VARCHAR(100),
                    -- Added: as in V0.11.4.0.
                    tkp_button_color INTEGER NOT NULL DEFAULT 0,
                    tkp_emoji VARCHAR(100),
                    tkp_max_open INTEGER NOT NULL DEFAULT 1,
                    tkp_allowed_role_ids TEXT NOT NULL DEFAULT '',
                    tkp_denied_role_ids TEXT NOT NULL DEFAULT '',
                    tkp_close_on_leave BOOLEAN NOT NULL DEFAULT FALSE,
                    tkp_close_after_days INTEGER NOT NULL DEFAULT 0,
                    tkp_rating BOOLEAN NOT NULL DEFAULT FALSE,
                    tkp_support_hours VARCHAR(500),
                    tkp_timezone VARCHAR(50) NOT NULL DEFAULT 'Europe/Berlin',
                    tkp_block_outside_hours BOOLEAN NOT NULL DEFAULT FALSE,
                    tkp_channel_id BIGINT NOT NULL,
                    tkp_message_id BIGINT,
                    tkp_mode INTEGER NOT NULL,
                    tkp_category_id BIGINT,
                    tkp_team_channel_id BIGINT,
                    tkp_team_role_ids TEXT NOT NULL,
                    tkp_title VARCHAR(100) NOT NULL,
                    tkp_description VARCHAR(2000) NOT NULL,
                    tkp_button_label VARCHAR(80) NOT NULL,
                    tkp_welcome VARCHAR(1000),
                    tkp_questions TEXT
                )
            """.trimIndent())
            // Added: as in V0.11.3.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_ticket_multi_panel (
                    pk_tkm_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    tkm_guild_id BIGINT NOT NULL,
                    -- Added: as in V0.11.6.0.
                    tkm_accent_color INTEGER,
                    tkm_image_url VARCHAR(2048),
                    tkm_channel_id BIGINT NOT NULL,
                    tkm_message_id BIGINT,
                    tkm_title VARCHAR(100) NOT NULL,
                    tkm_description VARCHAR(2000) NOT NULL,
                    tkm_dropdown BOOLEAN NOT NULL DEFAULT FALSE,
                    -- Added: as in V0.12.1.0.
                    tkm_layout INTEGER NOT NULL DEFAULT 0,
                    tkm_panel_ids TEXT NOT NULL
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_ticket (
                    pk_tkt_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    tkt_guild_id BIGINT NOT NULL,
                    -- Added: as in V0.11.4.0.
                    tkt_warning_message_id BIGINT,
                    tkt_rating INTEGER,
                    tkt_panel_id BIGINT,
                    tkt_panel_title VARCHAR(100) NOT NULL,
                    tkt_team_role_ids TEXT NOT NULL,
                    tkt_mode INTEGER NOT NULL,
                    tkt_parent_id BIGINT NOT NULL,
                    tkt_channel_id BIGINT,
                    tkt_opener_id BIGINT,
                    tkt_handler_id BIGINT,
                    tkt_opened_at BIGINT NOT NULL,
                    tkt_closed_at BIGINT,
                    tkt_closed_by BIGINT,
                    tkt_close_reason VARCHAR(500)
                )
            """.trimIndent())
            // Added: settings of /punishment as in V0.4.0.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_punishment_config (
                    pk_fk_puc_guild_id BIGINT PRIMARY KEY,
                    puc_warn_role_id BIGINT,
                    puc_mute_role_id BIGINT,
                    puc_appeal_channel_id BIGINT,
                    -- Added: as in V0.4.1.0.
                    puc_appeal_link VARCHAR(512)
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_user (
                    pk_usr_id BIGINT PRIMARY KEY,
                    usr_username VARCHAR(32) NOT NULL,
                    usr_displayname VARCHAR(100),
                    usr_avatar TEXT,
                    usr_banner TEXT,
                    usr_flags SMALLINT NOT NULL DEFAULT 0
                )
            """.trimIndent())
            // Changed: column names follow the migrations (gld_*), they were gl_* before.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_guild (
                    pk_gld_id BIGINT PRIMARY KEY,
                    gld_name TEXT NOT NULL,
                    gld_icon TEXT,
                    gld_owner_id BIGINT NOT NULL,
                    gld_flags SMALLINT NOT NULL DEFAULT 0,
                    gld_features INTEGER,
                    -- Added: as in V0.10.0.0.
                    gld_left_at BIGINT,
                    -- Added: as in V0.11.5.0.
                    gld_language INTEGER
                )
            """.trimIndent())
            // Added: as in V0.8.0.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_feature_release (
                    pk_ffr_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    ffr_guild_id BIGINT NOT NULL,
                    ffr_released_at BIGINT NOT NULL
                )
            """.trimIndent())
            // Added: honeypot table as in V0.3.0.0 and V0.3.2.0, with a boolean hpc_enabled.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_honeypot_config (
                    pk_hpc_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    hpc_guild_id BIGINT NOT NULL,
                    hpc_channel_id BIGINT NOT NULL UNIQUE,
                    hpc_enabled BOOLEAN NOT NULL DEFAULT TRUE,
                    hpc_content TEXT NOT NULL,
                    hpc_image_url VARCHAR(2048),
                    hpc_action_type INTEGER NOT NULL,
                    hpc_role_id BIGINT,
                    hpc_timeout_minutes BIGINT,
                    hpc_reason VARCHAR(512),
                    -- Added: exempt team roles as in V0.3.4.0.
                    hpc_exempt_role_ids TEXT,
                    -- Added: counter and DM as in V0.11.2.0.
                    hpc_hits BIGINT NOT NULL DEFAULT 0,
                    hpc_message_id BIGINT,
                    hpc_notify_user BOOLEAN NOT NULL DEFAULT TRUE,
                    hpc_invite_link VARCHAR(100),
                    hpc_created_at BIGINT NOT NULL,
                    hpc_updated_at BIGINT NOT NULL
                )
            """.trimIndent())
            // Added: status entries of the bot as in V0.1.0.0 and V0.1.1.0.
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_bot_status (
                    pk_bts_id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    bts_status VARCHAR(128) NOT NULL,
                    bts_activity BIGINT NOT NULL DEFAULT 0,
                    bts_url VARCHAR(10000)
                )
            """.trimIndent())
            stmt.execute("""
                CREATE TABLE IF NOT EXISTS table_member (
                    pk_fk_mbr_user_id BIGINT NOT NULL,
                    pk_fk_mbr_guild_id BIGINT NOT NULL,
                    mbr_flags BIGINT NOT NULL DEFAULT 0,
                    PRIMARY KEY (pk_fk_mbr_user_id, pk_fk_mbr_guild_id)
                )
            """.trimIndent())
        }
    }
    val database = Database.connect(url, driver = "org.h2.Driver")
    val dummyConfig = Config(
        discord = Discord("", "", "", ""),
        // Changed: the unused Features block was removed from Config.
        database = DbConfig("", "", "", 0, "", "")
    )
    return DBContext(DatabaseSource(dummyConfig, database))
}

suspend fun DBContext.createTestSchema() = Unit
