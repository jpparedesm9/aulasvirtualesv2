package cloud.aulasvirtuales.lms.withdrawal.internal;

/**
 * Enum: WithdrawalStatus
 *
 * Estados de una solicitud (spec C §3). REQUESTED y APPROVED son «abiertos»: a lo sumo uno por institución.
 *
 * Transiciones que implementa {@link WithdrawalService}:
 *
 * - REQUESTED a APPROVED (aprueba el portal), a REJECTED (rechaza el portal) o a CANCELLED (cancela la institución).
 * - APPROVED a PAID (con la referencia del pago externo) o a REJECTED (el «fallo de pago»).
 */
public enum WithdrawalStatus {
    REQUESTED, APPROVED, PAID, REJECTED, CANCELLED;

    /**
     * Function: open
     *
     * Verdadero si la solicitud sigue abierta (REQUESTED o APPROVED).
     */
    public boolean open() { return this == REQUESTED || this == APPROVED; }
}
