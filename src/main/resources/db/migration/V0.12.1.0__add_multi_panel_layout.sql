-- How a multi panel shows its panels.
--   tkm_layout: MultiPanelLayout ordinal, 0 = list with all buttons below, as before
alter table table_ticket_multi_panel
    add column "tkm_layout" integer not null default 0;
