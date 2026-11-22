package cloud.aulasvirtuales.lms.withdrawal.internal;

/**
 * Enum: WithdrawalStatus
 *
 * States of a request (spec C §3). REQUESTED and APPROVED are «open»: at most one per institution.
 *
 * Transitions implemented by {@link WithdrawalService}:
 *
 * - REQUESTED to APPROVED (approved by the portal), to REJECTED (rejected by the portal) or to CANCELLED (cancelled by the institution).
 * - APPROVED to PAID (with the external payment's reference) or to REJECTED (the «payment failure»).
 */
public enum WithdrawalStatus {
    REQUESTED, APPROVED, PAID, REJECTED, CANCELLED;

    /**
     * Function: open
     *
     * True if the request is still open (REQUESTED or APPROVED).
     */
    public boolean open() { return this == REQUESTED || this == APPROVED; }
}
