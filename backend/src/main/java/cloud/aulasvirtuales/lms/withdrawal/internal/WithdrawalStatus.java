package cloud.aulasvirtuales.lms.withdrawal.internal;

/** Estados de una solicitud (spec C §3). REQUESTED y APPROVED son «abiertos»: a lo sumo uno por institución. */
public enum WithdrawalStatus {
    REQUESTED, APPROVED, PAID, REJECTED, CANCELLED;

    public boolean open() { return this == REQUESTED || this == APPROVED; }
}
