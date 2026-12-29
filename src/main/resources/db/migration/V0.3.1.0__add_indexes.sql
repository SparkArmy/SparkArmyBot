-- Additive performance indexes for the honeypot/moderation tables.
-- Safe to apply on existing data (CREATE INDEX IF NOT EXISTS).
-- No schema changes to existing columns.

create index if not exists "idx_table_moderation_log_ml_guild_id"
    on "table_moderation_log" ("ml_guild_id");

create index if not exists "idx_table_moderation_log_ml_target_user_id"
    on "table_moderation_log" ("ml_target_user_id");

create index if not exists "idx_table_moderation_log_ml_executed_at"
    on "table_moderation_log" ("ml_executed_at");

create index if not exists "idx_table_moderation_log_ml_reverted_at"
    on "table_moderation_log" ("ml_reverted_at");

create index if not exists "idx_table_honeypot_config_hpc_guild_id"
    on "table_honeypot_config" ("hpc_guild_id");
