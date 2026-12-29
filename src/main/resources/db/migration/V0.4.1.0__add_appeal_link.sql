-- Link for appeals against bans, e.g. an appeal server or a form. Discord does not deliver
-- button clicks from DMs to the bot once it shares no server with the user.
alter table "table_punishment_config"
    add column "puc_appeal_link" varchar(512);
