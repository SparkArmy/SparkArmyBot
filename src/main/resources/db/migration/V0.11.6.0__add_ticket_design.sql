-- Look of the messages of ticket panels, and the names of tickets.
--   tkp/tkm_accent_color: 0xRRGGBB, null = blue
--   tkp/tkm_image_url:    image below the text, null = none
--   tkp_name_scheme:      name of new tickets with {number} and {panel}, null = ticket-{number}
alter table table_ticket_panel
    add column "tkp_accent_color" integer;
alter table table_ticket_panel
    add column "tkp_image_url" varchar(2048);
alter table table_ticket_panel
    add column "tkp_name_scheme" varchar(100);
alter table table_ticket_multi_panel
    add column "tkm_accent_color" integer;
alter table table_ticket_multi_panel
    add column "tkm_image_url" varchar(2048);
