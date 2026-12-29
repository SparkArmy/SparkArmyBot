-- Messages about new YouTube videos and Twitch streams.
--   ntf_platform:  NotificationPlatform ordinal, 0 = YouTube, 1 = Twitch
--   ntf_source_id: id of the YouTube channel or Twitch user, which stays the same if it is renamed
--   ntf_text:      own text with placeholders, null = default
create table "table_notification"
(
    "pk_ntf_id"       bigserial    not null
        constraint table_notification_id_pk
            primary key,
    "ntf_guild_id"    bigint       not null
        constraint fk_table_notification_ntf_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "ntf_platform"    integer      not null,
    "ntf_source_id"   varchar(64)  not null,
    "ntf_source_name" varchar(100) not null,
    "ntf_channel_id"  bigint       not null,
    "ntf_role_id"     bigint,
    "ntf_text"        varchar(1000),
    "ntf_created_at"  bigint       not null
);

create index "idx_table_notification_ntf_source" on "table_notification" ("ntf_platform", "ntf_source_id");
create index "idx_table_notification_ntf_guild_id" on "table_notification" ("ntf_guild_id");

-- What was posted already, so nothing is posted twice. Rows are deleted after some time.
--   ntp_content_id: id of the video or stream
--   ntp_ended_at:   Twitch only, null while the stream is live
create table "table_notification_post"
(
    "pk_ntp_id"           bigserial   not null
        constraint table_notification_post_id_pk
            primary key,
    "ntp_notification_id" bigint      not null
        constraint fk_table_notification_post_ntp_notification_id__pk_ntf_id
            references "table_notification"
            on update cascade
            on delete cascade,
    "ntp_content_id"      varchar(64) not null,
    "ntp_title"           varchar(200) not null,
    "ntp_url"             varchar(200) not null,
    "ntp_channel_id"      bigint      not null,
    "ntp_message_id"      bigint,
    "ntp_started_at"      bigint      not null,
    "ntp_posted_at"       bigint      not null,
    "ntp_ended_at"        bigint,
    constraint uk_table_notification_post_ntp_notification_id_ntp_content_id
        unique ("ntp_notification_id", "ntp_content_id")
);

-- Subscriptions at the hub of YouTube, one per channel for all servers.
--   yts_token:      part of the callback address, tells which subscription a call belongs to
--   yts_secret:     the hub signs its messages with it
--   yts_expires_at: null until the hub confirmed the subscription
create table "table_youtube_subscription"
(
    "pk_yts_id"        bigserial   not null
        constraint table_youtube_subscription_id_pk
            primary key,
    "yts_channel_id"   varchar(64) not null
        constraint uk_table_youtube_subscription_yts_channel_id
            unique,
    "yts_token"        varchar(64) not null,
    "yts_secret"       varchar(64) not null,
    "yts_requested_at" bigint      not null,
    "yts_expires_at"   bigint
);
