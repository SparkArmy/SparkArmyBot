package de.sparkarmy.model.honeypot

/**
 * Defines the status of a GDPR data deletion request.
 *
 * Each constant maps to an ordinal value (0-based) that is stored in the database
 * column `ddr_status` via Exposed's `enumeration()` function.
 *
 * - PENDING: Request submitted, awaiting admin review.
 * - APPROVED: Changed: no longer set, only old rows contain it. Kept because the ordinals are stored.
 * - COMPLETED: Admin approved the request, user data has been deleted/anonymized.
 * - REJECTED: Admin rejected the request.
 */
enum class DeletionStatus(val dbValue: Int) {
    PENDING(0),
    APPROVED(1),
    COMPLETED(2),
    REJECTED(3);
}
