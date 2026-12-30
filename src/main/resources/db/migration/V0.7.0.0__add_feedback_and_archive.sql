-- Where feedback of a category is posted.
--   fbc_category:     FeedbackCategory ordinal, 0 = Discord, 1 = community server
--   fbc_channel_id:   text channel, thread or forum
--   fbc_team_role_id: may set the status, besides admins
create table "table_feedback_channel"
(
    "pk_fbc_id"        bigserial not null
        constraint table_feedback_channel_id_pk
            primary key,
    "fbc_guild_id"     bigint    not null
        constraint fk_table_feedback_channel_fbc_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "fbc_category"     integer   not null,
    "fbc_channel_id"   bigint    not null,
    "fbc_team_role_id" bigint,
    constraint uk_table_feedback_channel_fbc_guild_id_fbc_category
        unique ("fbc_guild_id", "fbc_category")
);

--   fdb_channel_id: where it was posted; for forums the thread of the post
--   fdb_message_id: null until it is posted, and after it was erased
--   fdb_author_id:  null after the author asked for erasure, title and text are empty then
--   fdb_status:     FeedbackStatus ordinal
create table "table_feedback"
(
    "pk_fdb_id"      bigserial     not null
        constraint table_feedback_id_pk
            primary key,
    "fdb_guild_id"   bigint        not null
        constraint fk_table_feedback_fdb_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "fdb_category"   integer       not null,
    "fdb_channel_id" bigint,
    "fdb_message_id" bigint,
    "fdb_author_id"  bigint
        constraint fk_table_feedback_fdb_author_id__pk_usr_id
            references "table_user"
            on update cascade
            on delete set null,
    "fdb_title"      varchar(100)  not null,
    "fdb_text"       varchar(2000) not null,
    "fdb_status"     integer       not null default 0,
    "fdb_comment"    varchar(500),
    "fdb_created_at" bigint        not null
);

create index "idx_table_feedback_fdb_guild_id" on "table_feedback" ("fdb_guild_id");
create index "idx_table_feedback_fdb_author_id" on "table_feedback" ("fdb_author_id");

create table "table_feedback_vote"
(
    "pk_fbv_id"       bigserial not null
        constraint table_feedback_vote_id_pk
            primary key,
    "fbv_feedback_id" bigint    not null
        constraint fk_table_feedback_vote_fbv_feedback_id__pk_fdb_id
            references "table_feedback"
            on update cascade
            on delete cascade,
    "fbv_user_id"     bigint    not null
        constraint fk_table_feedback_vote_fbv_user_id__pk_usr_id
            references "table_user"
            on update cascade
            on delete cascade,
    "fbv_in_favor"    boolean   not null,
    constraint uk_table_feedback_vote_fbv_feedback_id_fbv_user_id
        unique ("fbv_feedback_id", "fbv_user_id")
);

create index "idx_table_feedback_vote_fbv_user_id" on "table_feedback_vote" ("fbv_user_id");

create table "table_archive_config"
(
    "pk_acf_id"       bigserial not null
        constraint table_archive_config_id_pk
            primary key,
    "acf_guild_id"    bigint    not null
        constraint uk_table_archive_config_acf_guild_id
            unique
        constraint fk_table_archive_config_acf_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "acf_category_id" bigint    not null
);

-- What is needed to restore an archived channel.
--   ach_category_id: former category, null = none
--   ach_overrides:   former write permissions which were changed, as id:allow:deny, comma-separated
create table "table_archived_channel"
(
    "pk_ach_id"       bigserial not null
        constraint table_archived_channel_id_pk
            primary key,
    "ach_guild_id"    bigint    not null
        constraint fk_table_archived_channel_ach_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "ach_channel_id"  bigint    not null
        constraint uk_table_archived_channel_ach_channel_id
            unique,
    "ach_category_id" bigint,
    "ach_overrides"   text      not null
);

create index "idx_table_archived_channel_ach_guild_id" on "table_archived_channel" ("ach_guild_id");
