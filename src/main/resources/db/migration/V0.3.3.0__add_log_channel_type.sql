-- GDPR notification channel: add a type column to table_guild_log_channel so a
-- guild can have one log channel per type (GENERAL, MODERATION, GDPR).
--
-- Naming conventions (see V0.3.0.0__create_honeypot_tables.sql):
--   - uk_table_<table>_<col>[_<col>] for unique constraints

alter table table_guild_log_channel
    add column "glc_type" integer not null default 0;

-- Backfill any existing rows to type 0 (GENERAL).
update table_guild_log_channel
set "glc_type" = 0
where "glc_type" is null;

-- Replace the single-column unique constraint with a composite one on (guild, type).
alter table table_guild_log_channel
    drop constraint uk_table_guild_log_channel_glc_guild_id;

alter table table_guild_log_channel
    add constraint uk_table_guild_log_channel_glc_guild_id_type
        unique ("glc_guild_id", "glc_type");
