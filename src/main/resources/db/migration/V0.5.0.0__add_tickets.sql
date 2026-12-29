-- Ticket panels: messages with a button which opens a ticket.
--   tkp_mode:            TicketMode ordinal, 0 = private thread, 1 = own channel
--   tkp_category_id:     category for tickets with an own channel, null = that of the panel
--   tkp_team_channel_id: threads only; the team is told here and joins with a button.
--                        Without it, the team roles are pinged in the thread.
--   tkp_team_role_ids:   comma-separated
--   tkp_questions:       up to 5 questions asked before opening, one per line
create table "table_ticket_panel"
(
    "pk_tkp_id"           bigserial     not null
        constraint table_ticket_panel_id_pk
            primary key,
    "tkp_guild_id"        bigint        not null
        constraint fk_table_ticket_panel_tkp_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "tkp_channel_id"      bigint        not null,
    "tkp_message_id"      bigint,
    "tkp_mode"            integer       not null,
    "tkp_category_id"     bigint,
    "tkp_team_channel_id" bigint,
    "tkp_team_role_ids"   text          not null,
    "tkp_title"           varchar(100)  not null,
    "tkp_description"     varchar(2000) not null,
    "tkp_button_label"    varchar(80)   not null,
    "tkp_welcome"         varchar(1000),
    "tkp_questions"       text
);

create index "idx_table_ticket_panel_tkp_guild_id" on "table_ticket_panel" ("tkp_guild_id");

-- Tickets keep the title and team roles of their panel, which can be changed or deleted later.
--   tkt_parent_id: channel of the panel, to find the archived thread when reopening
create table "table_ticket"
(
    "pk_tkt_id"         bigserial    not null
        constraint table_ticket_id_pk
            primary key,
    "tkt_guild_id"      bigint       not null
        constraint fk_table_ticket_tkt_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "tkt_panel_id"      bigint
        constraint fk_table_ticket_tkt_panel_id__pk_tkp_id
            references "table_ticket_panel"
            on update cascade
            on delete set null,
    "tkt_panel_title"   varchar(100) not null,
    "tkt_team_role_ids" text         not null,
    "tkt_mode"          integer      not null,
    "tkt_parent_id"     bigint       not null,
    "tkt_channel_id"    bigint,
    "tkt_opener_id"     bigint
        constraint fk_table_ticket_tkt_opener_id__pk_usr_id
            references "table_user"
            on update cascade
            on delete set null,
    "tkt_handler_id"    bigint
        constraint fk_table_ticket_tkt_handler_id__pk_usr_id
            references "table_user"
            on update cascade
            on delete set null,
    "tkt_opened_at"     bigint       not null,
    "tkt_closed_at"     bigint,
    "tkt_closed_by"     bigint
        constraint fk_table_ticket_tkt_closed_by__pk_usr_id
            references "table_user"
            on update cascade
            on delete set null,
    "tkt_close_reason"  varchar(500)
);

create index "idx_table_ticket_tkt_guild_id" on "table_ticket" ("tkt_guild_id");
create index "idx_table_ticket_tkt_channel_id" on "table_ticket" ("tkt_channel_id");
create index "idx_table_ticket_tkt_opener_id" on "table_ticket" ("tkt_opener_id");
