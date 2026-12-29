-- Correct timestamp column types to match Exposed column definitions (long/epoch millis).
-- The V0.3.0.0 baseline declared these as timestamptz; Exposed persists them as bigint epoch millis.
-- Converts existing timestamptz values to epoch millis via extract(epoch from ...) * 1000.
-- Default values must be dropped and re-created because PostgreSQL cannot
-- automatically cast a timestamptz default (now()) to bigint.

alter table "table_honeypot_config"
    alter column "hpc_created_at" drop default,
    alter column "hpc_created_at" type bigint using (extract(epoch from "hpc_created_at") * 1000)::bigint,
    alter column "hpc_created_at" set default extract(epoch from now()) * 1000,
    alter column "hpc_updated_at" drop default,
    alter column "hpc_updated_at" type bigint using (extract(epoch from "hpc_updated_at") * 1000)::bigint,
    alter column "hpc_updated_at" set default extract(epoch from now()) * 1000;

alter table "table_moderation_log"
    alter column "ml_executed_at" drop default,
    alter column "ml_executed_at" type bigint using (extract(epoch from "ml_executed_at") * 1000)::bigint,
    alter column "ml_executed_at" set default extract(epoch from now()) * 1000,
    alter column "ml_reverted_at" type bigint using (extract(epoch from "ml_reverted_at") * 1000)::bigint;

alter table "table_data_deletion_request"
    alter column "ddr_requested_at" drop default,
    alter column "ddr_requested_at" type bigint using (extract(epoch from "ddr_requested_at") * 1000)::bigint,
    alter column "ddr_requested_at" set default extract(epoch from now()) * 1000,
    alter column "ddr_processed_at" type bigint using (extract(epoch from "ddr_processed_at") * 1000)::bigint;
