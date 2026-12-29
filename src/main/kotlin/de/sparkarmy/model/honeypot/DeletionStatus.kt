package de.sparkarmy.model.honeypot

/**
 * Defines the status of a GDPR data deletion request.
 *
 * Each constant maps to an ordinal value (0-based) that is stored in the database
 * column `ddr_status` via Exposed's `enumeration()` function.
 *
 * - PENDING: Request submitted, awaiting admin review.
 * - APPROVED: Admin approved the request, processing in progress.
 * - COMPLETED: User data has been deleted/anonymized.
 * - REJECTED: Admin rejected the request.
 */
enum class DeletionStatus(val dbValue: Int) {
    PENDING(0),
    APPROVED(1),
    COMPLETED(2),
    REJECTED(3);
}
