-- Team roles whose members may write in a honeypot channel without being punished.
-- Comma-separated role ids; null means that no role is exempt.

alter table table_honeypot_config
    add column "hpc_exempt_role_ids" text;
