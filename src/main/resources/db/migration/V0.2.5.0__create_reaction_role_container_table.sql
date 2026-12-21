CREATE TABLE table_reaction_role_container
(
    id          BIGSERIAL PRIMARY KEY,
    guild_id    BIGINT NOT NULL,
    message_id  BIGINT NOT NULL UNIQUE,
    title       VARCHAR(200),
    description VARCHAR(1000)
);
