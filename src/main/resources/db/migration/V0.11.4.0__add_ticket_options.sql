-- Further settings of ticket panels, all of them off by default.
--   tkp_button_color:        TicketColor ordinal
--   tkp_max_open:            open tickets per person
--   tkp_allowed_role_ids:    comma-separated, only these may open tickets; empty = everyone
--   tkp_denied_role_ids:     comma-separated, these may not, even if another role is allowed
--   tkp_close_after_days:    days without an answer of the opener until they are warned, 0 = never
--   tkp_support_hours:       one entry per line, see SupportHours; null = always open
--   tkp_block_outside_hours: whether tickets cannot be opened then, or only get a notice
alter table table_ticket_panel
    add column "tkp_button_color" integer not null default 0;
alter table table_ticket_panel
    add column "tkp_emoji" varchar(100);
alter table table_ticket_panel
    add column "tkp_max_open" integer not null default 1;
alter table table_ticket_panel
    add column "tkp_allowed_role_ids" text not null default '';
alter table table_ticket_panel
    add column "tkp_denied_role_ids" text not null default '';
alter table table_ticket_panel
    add column "tkp_close_on_leave" boolean not null default false;
alter table table_ticket_panel
    add column "tkp_close_after_days" integer not null default 0;
alter table table_ticket_panel
    add column "tkp_rating" boolean not null default false;
alter table table_ticket_panel
    add column "tkp_support_hours" varchar(500);
alter table table_ticket_panel
    add column "tkp_timezone" varchar(50) not null default 'Europe/Berlin';
alter table table_ticket_panel
    add column "tkp_block_outside_hours" boolean not null default false;

--   tkt_warning_message_id: warning that the ticket is closed soon, null = none
--   tkt_rating:             1 to 5 stars of the opener
alter table table_ticket
    add column "tkt_warning_message_id" bigint;
alter table table_ticket
    add column "tkt_rating" integer;
