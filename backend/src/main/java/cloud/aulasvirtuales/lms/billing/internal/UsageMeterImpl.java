package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import cloud.aulasvirtuales.lms.billing.UsageMeter;
import java.time.LocalDate;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: UsageMeterImpl
 *
 * Suma uso al mes en curso bajo el bloqueo de la fila (institución, mes). Lo que excede el cupo del plan se carga a los paquetes mientras
 * haya saldo; el resto queda registrado igual (si los cupos no se imponen, la institución simplemente supera el cupo). Siempre en una
 * transacción propia ({@code REQUIRES_NEW}): la medición no participa en la transacción de quien mide y nunca lanza.
 */
@Component
class UsageMeterImpl implements UsageMeter {

    private static final Logger log = LoggerFactory.getLogger(UsageMeterImpl.class);

    private final UsageStore usage;
    private final CreditStore credits;
    private final BillingPlanStore plans;
    private final SubscriptionStore subs;
    private final EntitlementService entitlements;
    private final TransactionTemplate tx;

    UsageMeterImpl(UsageStore usage, CreditStore credits, BillingPlanStore plans, SubscriptionStore subs, EntitlementService entitlements,
                   PlatformTransactionManager txManager) {
        this.usage = usage;
        this.credits = credits;
        this.plans = plans;
        this.subs = subs;
        this.entitlements = entitlements;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override public void addAiCalls(UUID tenantId, int calls) { add(tenantId, CreditKind.AI, calls); }
    @Override public void addMeetingMinutes(UUID tenantId, int participantMinutes) { add(tenantId, CreditKind.MEETING, participantMinutes); }
    @Override public void addRecordingMinutes(UUID tenantId, int minutes) { add(tenantId, CreditKind.RECORDING, minutes); }

    @Override
    public void addTranscriptionSeconds(UUID tenantId, long seconds) {
        if (seconds <= 0) return;
        guarded(tenantId, () -> {
            LocalDate month = UsageStore.currentMonth();
            usage.lockForUpdate(tenantId, month);
            usage.add(tenantId, month, "transcription_seconds", seconds, 0);
        });
    }

    /**
     * Function: add
     *
     * Suma las unidades bajo el bloqueo de la fila (institución, mes). Lo que excede el cupo del plan se carga al saldo de paquetes del
     * tipo, hasta donde alcance; después invalida el derecho en caché. Las unidades no positivas no hacen nada.
     */
    private void add(UUID tenantId, CreditKind kind, long units) {
        if (units <= 0) return;
        guarded(tenantId, () -> {
            LocalDate month = UsageStore.currentMonth();
            UsageStore.Usage u = usage.lockForUpdate(tenantId, month);
            Integer limit = entitlements.planLimit(tenantId, kind);
            long fromCredits = 0;
            if (limit != null) {
                long usedFromPlan = usedFromPlan(u, kind);
                long overflow = Math.max(0, usedFromPlan + units - limit);
                fromCredits = Math.min(overflow, credits.balance(tenantId, kind));
            }
            usage.add(tenantId, month, CreditStore.usageColumn(kind), units, fromCredits);
        });
        entitlements.invalidate(tenantId);
    }

    private static long usedFromPlan(UsageStore.Usage u, CreditKind kind) {
        return switch (kind) {
            case AI -> u.aiCalls() - u.aiFromCredits();
            case MEETING -> u.meetingMinutes() - u.meetingFromCredits();
            case RECORDING -> u.recordingMinutes() - u.recordingFromCredits();
        };
    }

    /**
     * Function: guarded
     *
     * Corre el trabajo en una transacción propia y registra el fallo en vez de propagarlo: medir nunca rompe la operación medida.
     */
    private void guarded(UUID tenantId, Runnable work) {
        try {
            tx.executeWithoutResult(s -> work.run());
        } catch (RuntimeException e) {
            log.warn("Medición de uso no registrada para la institución {}: {}", tenantId, e.getClass().getSimpleName());
        }
    }
}
