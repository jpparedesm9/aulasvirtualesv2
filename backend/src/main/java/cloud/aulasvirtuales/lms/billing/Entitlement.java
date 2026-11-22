package cloud.aulasvirtuales.lms.billing;

import java.time.Instant;

/**
 * Class: Entitlement
 *
 * Lo que el plan vigente concede a una institución (modelo v2, ADR-0101). Sin suscripción vigente es el plan FREE: {@code status} y
 * {@code periodEnd} nulos. {@code maxUsers} nulo = sin tope. Una institución {@code exempt} (ADR-0103) tiene todo sin límite y sin
 * suscripción. {@code quotas} lleva el uso del mes y los cupos del plan; {@code quotasEnforced} dice si esos cupos limitan de verdad
 * ({@code app.billing.enforce-quotas}) o solo se miden.
 */
public record Entitlement(String planCode, PlanKind kind, Integer maxUsers, int usedUsers, boolean aiEnabled, boolean sellingEnabled,
                          SubscriptionStatus status, Instant periodEnd, boolean cancelAtPeriodEnd,
                          boolean exempt, Quotas quotas, Long videoBytesLimit, int commissionPct, boolean quotasEnforced) {

    /**
     * Function: Entitlement
     *
     * Derecho clásico (sin cupos ni exención): compatibilidad con el código y las pruebas anteriores a v2.
     */
    public Entitlement(String planCode, PlanKind kind, Integer maxUsers, int usedUsers, boolean aiEnabled, boolean sellingEnabled,
                       SubscriptionStatus status, Instant periodEnd, boolean cancelAtPeriodEnd) {
        this(planCode, kind, maxUsers, usedUsers, aiEnabled, sellingEnabled, status, periodEnd, cancelAtPeriodEnd, false, Quotas.UNLIMITED, null, 0, false);
    }

    /**
     * Function: unlimited
     *
     * Verdadero si el plan no tiene tope de usuarios.
     */
    public boolean unlimited() { return maxUsers == null; }
    /**
     * Function: hasFreeSlot
     *
     * Verdadero si todavía cabe otro usuario bajo el tope del plan.
     */
    public boolean hasFreeSlot() { return maxUsers == null || usedUsers < maxUsers; }

    /**
     * Class: Quota
     *
     * Un cupo mensual. {@code limit} nulo = sin límite. {@code used} es todo lo consumido este mes (incluido lo cubierto por paquetes),
     * {@code fromCredits} la parte cubierta por paquetes y {@code credits} el saldo de paquetes que queda.
     */
    public record Quota(Integer limit, long used, long fromCredits, long credits) {
        public static final Quota UNLIMITED = new Quota(null, 0, 0, 0);
        public boolean unlimited() { return limit == null; }
        /**
         * Function: planRemaining
         *
         * Lo que queda del cupo del plan este mes.
         */
        public long planRemaining() { return unlimited() ? Long.MAX_VALUE : Math.max(0, limit - (used - fromCredits)); }
        /**
         * Function: remaining
         *
         * Cupo del plan más créditos.
         */
        public long remaining() { return unlimited() ? Long.MAX_VALUE : Math.min(Long.MAX_VALUE - credits, planRemaining()) + credits; }
        public boolean exhausted() { return !unlimited() && remaining() <= 0; }
        public Quota withUsage(long used, long fromCredits, long credits) { return new Quota(limit, used, fromCredits, credits); }
    }

    /**
     * Class: Quotas
     *
     * Cupos de IA (consultas), reuniones (minutos por participante), grabación (minutos) y transcripción (minutos).
     */
    public record Quotas(Quota aiCalls, Quota meetingMinutes, Quota recordingMinutes, Quota transcriptionMinutes) {
        public static final Quotas UNLIMITED = new Quotas(Quota.UNLIMITED, Quota.UNLIMITED, Quota.UNLIMITED, Quota.UNLIMITED);
    }
}
