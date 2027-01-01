-- Counter below the message of a honeypot, and the DM to punished members.
--   hpc_hits:        how often the honeypot was triggered
--   hpc_message_id:  message of the bot in the channel, null = none or posted before this version
--   hpc_notify_user: whether punished members get a DM
--   hpc_invite_link: invite in the DM, null = none
alter table table_honeypot_config
    add column "hpc_hits" bigint not null default 0;
alter table table_honeypot_config
    add column "hpc_message_id" bigint;
alter table table_honeypot_config
    add column "hpc_notify_user" boolean not null default true;
alter table table_honeypot_config
    add column "hpc_invite_link" varchar(100);
