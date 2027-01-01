-- Entries were only added by hand before, with ids of their own. New ones of /bot-status are numbered
-- by the sequence of the column, which therefore has to continue after the highest existing id.
select setval(
    pg_get_serial_sequence('table_bot_status', 'pk_bts_id'),
    (select coalesce(max("pk_bts_id"), 0) + 1 from "table_bot_status"),
    false
);
