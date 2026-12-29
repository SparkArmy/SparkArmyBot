-- Honeypot feature: database schema
-- Created as part of the HoneypotBot-inspired feature implementation.
-- All tables follow the existing project naming conventions:
--   - table_<name> for table names
--   - <prefix>_<column> for column names (e.g., hpc_ for honeypot_config)
--   - table_<name>_id_pk for primary key constraints
--   - fk_table_<table>_<col>__<ref_table>_<ref_col> for foreign keys
--   - uk_table_<table>_<col> for unique constraints
--   - Quoted identifiers for all table and column names

create table table_honeypot_config
(
    "pk_hpc_id"           bigserial    not null
        constraint table_honeypot_config_id_pk
            primary key,
    "hpc_guild_id"        bigint       not null
        constraint fk_table_honeypot_config_hpc_guild_id__pk_gld_id
            references table_guild
            on update cascade
            on delete cascade,
    "hpc_channel_id"      bigint       not null
        constraint uk_table_honeypot_config_hpc_channel_id
            unique,
    "hpc_enabled"         boolean      not null default true,
    "hpc_content"         text         not null,
    "hpc_image_url"       varchar(2048),
    "hpc_action_type"     integer      not null,
    "hpc_role_id"         bigint,
    "hpc_timeout_minutes" bigint,
    "hpc_reason"          varchar(512),
    "hpc_created_at"      timestamptz  not null default now(),
    "hpc_updated_at"      timestamptz  not null default now()
);

create table table_moderation_log
(
    "pk_ml_id"            bigserial    not null
        constraint table_moderation_log_id_pk
            primary key,
    "ml_guild_id"         bigint       not null
        constraint fk_table_moderation_log_ml_guild_id__pk_gld_id
            references table_guild
            on update cascade
            on delete cascade,
    "ml_target_user_id"   bigint       not null
        constraint fk_table_moderation_log_ml_target_user_id__pk_usr_id
            references table_user
            on update cascade
            on delete cascade,
    "ml_executor_user_id" bigint
        constraint fk_table_moderation_log_ml_executor_user_id__pk_usr_id
            references table_user
            on update cascade
            on delete set null,
    "ml_source"           integer      not null default 0,
    "ml_action_type"      integer      not null,
    "ml_role_id"          bigint,
    "ml_reason"           varchar(1024),
    "ml_duration_minutes" bigint,
    "ml_executed_at"      timestamptz  not null default now(),
    "ml_reverted_by"      bigint
        constraint fk_table_moderation_log_ml_reverted_by__pk_usr_id
            references table_user
            on update cascade
            on delete set null,
    "ml_reverted_at"      timestamptz,
    "ml_revert_reason"    varchar(512)
);

create table table_guild_log_channel
(
    "pk_glc_id"    bigserial    not null
        constraint table_guild_log_channel_id_pk
            primary key,
    "glc_guild_id" bigint       not null
        constraint fk_table_guild_log_channel_glc_guild_id__pk_gld_id
            references table_guild
            on update cascade
            on delete cascade
        constraint uk_table_guild_log_channel_glc_guild_id
            unique,
    "glc_channel_id" bigint     not null
);

create table table_data_deletion_request
(
    "pk_ddr_id"         bigserial    not null
        constraint table_data_deletion_request_id_pk
            primary key,
    "ddr_user_id"       bigint       not null
        constraint fk_table_data_deletion_request_ddr_user_id__pk_usr_id
            references table_user
            on update cascade
            on delete cascade,
    "ddr_guild_id"      bigint
        constraint fk_table_data_deletion_request_ddr_guild_id__pk_gld_id
            references table_guild
            on update cascade
            on delete set null,
    "ddr_status"        integer      not null default 0,
    "ddr_requested_at"  timestamptz  not null default now(),
    "ddr_processed_at"  timestamptz,
    "ddr_processed_by"  bigint
        constraint fk_table_data_deletion_request_ddr_processed_by__pk_usr_id
            references table_user
            on update cascade
            on delete set null,
    "ddr_reason"        varchar(512)
);
