-- Language of everything several people can see: log messages, tickets, notifications, DMs.
--   gld_language: BotLanguage ordinal; null = preferred language of a community server, otherwise German
alter table table_guild
    add column "gld_language" integer;
