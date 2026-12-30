-- When /features changed the commands of a server, to limit how often that is possible.
-- Rows are deleted once they no longer count.
--   ffr_released_at: epoch milliseconds
create table "table_feature_release"
(
    "pk_ffr_id"       bigserial not null
        constraint table_feature_release_id_pk
            primary key,
    "ffr_guild_id"    bigint    not null
        constraint fk_table_feature_release_ffr_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "ffr_released_at" bigint    not null
);

create index "idx_table_feature_release_ffr_guild_id" on "table_feature_release" ("ffr_guild_id");
