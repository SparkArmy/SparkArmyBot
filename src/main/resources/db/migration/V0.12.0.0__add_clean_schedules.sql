-- Channels which are emptied regularly.
--   cls_interval_days: every how many days
--   cls_next_at:       when that is due, in milliseconds; only older messages are deleted then
create table "table_clean_schedule"
(
    "pk_cls_id"         bigserial not null
        constraint table_clean_schedule_id_pk
            primary key,
    "cls_guild_id"      bigint    not null
        constraint fk_table_clean_schedule_cls_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "cls_channel_id"    bigint    not null
        constraint uk_table_clean_schedule_cls_channel_id
            unique,
    "cls_interval_days" integer   not null,
    "cls_next_at"       bigint    not null
);
