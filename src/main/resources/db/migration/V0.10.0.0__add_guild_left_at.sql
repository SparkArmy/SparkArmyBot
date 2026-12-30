-- When the bot left the server, in milliseconds; null while it is a member.
-- All data of the server is deleted some time afterwards.
alter table "table_guild"
    add column "gld_left_at" bigint;
