-- Neue Spalten auf ReactionRole (Draft / Publish Redesign)
alter table table_reaction_role
    add column rr_draft_group_id varchar(255);

alter table table_reaction_role
    add column rr_status varchar(50) default 'DRAFT';

alter table table_reaction_role
    add column rr_label varchar(100);

alter table table_reaction_role
    add column rr_is_configured boolean default false;

alter table table_reaction_role
    add column rr_source_message_id bigint;

-- Neue Mapping-Tabelle für Ziel-Channels (Multiselect)
create table table_reaction_role_target_channel
(
    id               bigserial primary key,
    reaction_role_id bigint not null references table_reaction_role (pk_rr_id) on delete cascade,
    channel_id       bigint not null
);
