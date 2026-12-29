-- Log message of a deletion request, so its buttons can be removed once the request is closed
-- by a command. Null for requests whose message was posted earlier or could not be delivered.

alter table "table_data_deletion_request"
    add column "ddr_log_channel_id" bigint,
    add column "ddr_log_message_id" bigint;
