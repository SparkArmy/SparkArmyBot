-- Draft / Publish Redesign: store draft message location + per-channel published message IDs
alter table table_reaction_role
    add column rr_draft_channel_id bigint;

alter table table_reaction_role
    add column rr_draft_message_id bigint;

-- Mapping: which published message ID lives in which channel per reaction role
create table table_reaction_role_published_message
(
    id               bigserial primary key,
    reaction_role_id bigint not null references table_reaction_role (pk_rr_id) on delete cascade,
    channel_id       bigint not null,
    message_id       bigint not null
);

create index idx_rrpm_reaction_role_id on table_reaction_role_published_message (reaction_role_id);
create index idx_rrpm_channel_id on table_reaction_role_published_message (channel_id);
