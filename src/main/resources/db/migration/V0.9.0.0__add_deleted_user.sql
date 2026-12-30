-- Stands for every user whose data was erased. An approved deletion request replaces the id of the
-- user in the moderation log by this one, before it only removed the reasons.
insert into "table_user" ("pk_usr_id", "usr_username", "usr_flags")
values (0, 'Deleted User', 0)
on conflict do nothing;

-- Requests approved before are caught up on, recognizable by the erased reason.
-- Punishments still in force keep the id, otherwise e.g. a temporary ban would never end.
-- Types in force for some time: 0 ban, 2 timeout, 10 warning, 11 mute, 12 temporary ban.
update "table_moderation_log"
set "ml_target_user_id" = 0
where "ml_reason" = '[GELÖSCHT DSGVO]'
  and ("ml_ended_at" is not null
    or "ml_reverted_at" is not null
    or ("ml_expires_at" is null
        and ("ml_action_type" not in (0, 2, 10, 11, 12)
            or "ml_executed_at" + "ml_duration_minutes" * 60000 <= extract(epoch from current_timestamp) * 1000)));
