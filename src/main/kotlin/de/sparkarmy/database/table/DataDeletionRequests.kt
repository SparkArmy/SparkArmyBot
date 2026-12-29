package de.sparkarmy.database.table

import de.sparkarmy.model.honeypot.DeletionStatus
import org.jetbrains.exposed.v1.core.dao.id.EntityID
import org.jetbrains.exposed.v1.core.dao.id.IdTable

/**
 * Table: table_data_deletion_request
 *
 * GDPR compliance: Tracks user requests for deletion of their logged data.
 *
 * Column storage (Exposed 1.6.1 compatible):
 * - ddr_status: INTEGER storing DeletionStatus ordinal.
 * - ddr_requested_at / ddr_processed_at: BIGINT storing epoch milliseconds.
 */
object DataDeletionRequests : IdTable<Long>("table_data_deletion_request") {
    override val id = long("pk_ddr_id").entityId().autoIncrement()

    val userId        = long("ddr_user_id")
    val guildId       = long("ddr_guild_id").nullable()
    val deletionStatus = integer("ddr_status").default(0)
    val requestedAt   = long("ddr_requested_at")
    val processedAt   = long("ddr_processed_at").nullable()
    val processedBy   = long("ddr_processed_by").nullable()
    val reason        = varchar("ddr_reason", 512).nullable()
}
