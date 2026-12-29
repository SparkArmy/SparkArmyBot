-- Titles and descriptions belong to a draft group instead of a message. Unpublished ones used to
-- share message id 0, which is unique: only one server at a time could have a draft.
alter table table_reaction_role_container
    add column rrc_draft_group_id varchar(255);

alter table table_reaction_role_container
    alter column rrc_message_id drop not null;

-- Published ones: found by the first message, or by the message of any channel.
update table_reaction_role_container
set rrc_draft_group_id = (select max(rr.rr_draft_group_id)
                          from table_reaction_role rr
                          where rr.fk_rr_guild_id = rrc_guild_id
                            and (rr.rr_source_message_id = rrc_message_id
                              or exists (select 1
                                         from table_reaction_role_published_message pm
                                         where pm.reaction_role_id = rr.pk_rr_id
                                           and pm.message_id = rrc_message_id)))
where rrc_message_id <> 0;

-- The draft: belongs to the newest unpublished group of its server.
update table_reaction_role_container
set rrc_draft_group_id = (select rr.rr_draft_group_id
                          from table_reaction_role rr
                          where rr.fk_rr_guild_id = rrc_guild_id
                            and rr.rr_status = 'DRAFT'
                            and rr.rr_source_message_id is null
                          order by rr.pk_rr_id desc
                          limit 1),
    rrc_message_id     = null
where rrc_message_id = 0;
