-- Messages which offer several ticket panels at once.
--   tkm_dropdown:  whether the panels are a select menu instead of buttons
--   tkm_panel_ids: comma-separated, at least one
create table "table_ticket_multi_panel"
(
    "pk_tkm_id"       bigserial     not null
        constraint table_ticket_multi_panel_id_pk
            primary key,
    "tkm_guild_id"    bigint        not null
        constraint fk_table_ticket_multi_panel_tkm_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "tkm_channel_id"  bigint        not null,
    "tkm_message_id"  bigint,
    "tkm_title"       varchar(100)  not null,
    "tkm_description" varchar(2000) not null,
    "tkm_dropdown"    boolean       not null default false,
    "tkm_panel_ids"   text          not null
);

create index "idx_table_ticket_multi_panel_tkm_guild_id" on "table_ticket_multi_panel" ("tkm_guild_id");
