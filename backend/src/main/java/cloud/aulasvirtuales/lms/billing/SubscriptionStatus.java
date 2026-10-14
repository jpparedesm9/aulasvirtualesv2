package cloud.aulasvirtuales.lms.billing;

/** Estado de una suscripción; los no terminales son PENDING, ACTIVE y PAST_DUE. */
public enum SubscriptionStatus {
    PENDING, ACTIVE, PAST_DUE, CANCELLED, EXPIRED;

    public boolean open() { return this == PENDING || this == ACTIVE || this == PAST_DUE; }
}
