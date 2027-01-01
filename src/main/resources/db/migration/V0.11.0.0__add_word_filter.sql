-- Settings of the word filter. The words themselves are only stored in the AutoMod rule at Discord.
--   wfc_rule_id:          AutoMod rule of the bot, null = there is none as no word is set
--   wfc_alert_channel_id: where Discord reports blocked messages, null = nowhere
--   wfc_timeout_seconds:  timeout for blocked messages, 0 = none
--   wfc_exempt_*_ids:     comma-separated, not filtered
create table "table_word_filter_config"
(
    "pk_wfc_id"              bigserial not null
        constraint table_word_filter_config_id_pk
            primary key,
    "wfc_guild_id"           bigint    not null
        constraint uk_table_word_filter_config_wfc_guild_id
            unique
        constraint fk_table_word_filter_config_wfc_guild_id__pk_gld_id
            references "table_guild"
            on update cascade
            on delete cascade,
    "wfc_rule_id"            bigint,
    "wfc_alert_channel_id"   bigint,
    "wfc_timeout_seconds"    bigint    not null default 0,
    "wfc_exempt_role_ids"    text      not null default '',
    "wfc_exempt_channel_ids" text      not null default ''
);
