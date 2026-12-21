ALTER TABLE table_reaction_role_container
    RENAME COLUMN guild_id TO rrc_guild_id;
ALTER TABLE table_reaction_role_container
    RENAME COLUMN message_id TO rrc_message_id;
ALTER TABLE table_reaction_role_container
    RENAME COLUMN title TO rrc_title;
ALTER TABLE table_reaction_role_container
    RENAME COLUMN description TO rrc_description;
