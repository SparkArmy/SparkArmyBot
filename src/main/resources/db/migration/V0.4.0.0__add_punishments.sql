-- Punishments are stored in table_moderation_log like all other moderation actions.
--   ml_expires_at:  when a temporary punishment ends (epoch millis), null if it is permanent
--   ml_ended_at:    when it ended, expired or lifted by hand; null while it is in force
--   ml_channel_id:  channel in which the command was used
--   ml_appealed_at: when the punished user appealed, only possible once

alter table "table_moderation_log"
    add column "ml_expires_at" bigint,
    add column "ml_ended_at" bigint,
    add column "ml_channel_id" bigint,
    add column "ml_appealed_at" bigint;

-- For the background job, which only looks at temporary punishments still in force.
create index "idx_table_moderation_log_ml_expires_at"
    on "table_moderation_log" ("ml_expires_at")
    where "ml_ended_at" is null and "ml_reverted_at" is null;

create table "table_punishment_config"
(
    "pk_fk_puc_guild_id"    bigint not null
        constraint table_punishment_config_id_pk
            primary key
        constraint fk_table_punishment_config_pk_fk_puc_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "puc_warn_role_id"      bigint,
    "puc_mute_role_id"      bigint,
    "puc_appeal_channel_id" bigint
);
