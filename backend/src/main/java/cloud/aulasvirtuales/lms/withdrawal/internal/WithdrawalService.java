package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ciclo de vida de un retiro (spec C §3). Cada escritura es una transacción corta cuya primera sentencia es el bloqueo de la
 * institución; relee el estado bajo el bloqueo, decide y escribe la fila, sus asientos y su evento a la vez. Lo que no es de base de
 * datos (validar y cifrar el destino) va antes de abrirla; los avisos, después del commit (Tarea 5). Una transición repetida es un no-op.
 * Las rutas de la institución comprueban que el retiro sea suyo (los métodos del almacén filtran solo por id) y responden 404 si no.
 */
@Service
public class WithdrawalService {

    /** Solicitudes por institución en 24 h, contando canceladas y rechazadas (R12). */
    static final int REQUESTS_PER_DAY = 5;
    /** Compromiso mostrado a la institución: «se procesa en hasta 24 h» (spec C §1). */
    public static final int PROCESSING_HOURS = 24;
    static final String TENANT_USER = "TENANT_USER";
    static final String PLATFORM_USER = "PLATFORM_USER";

    public record Summary(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, Withdrawal open) { }

    /** La fila releída y si la llamada cambió algo (una repetición idempotente no avisa ni audita). */
    public record Result(Withdrawal withdrawal, boolean changed) { }

    private final WithdrawalStore store;
    private final WithdrawalLedgerStore ledger;
    private final TenantBalance balance;
    private final WithdrawalSettings settings;
    private final Destinations destinations;
    private final SecretBox box;
    private final TransactionTemplate tx;

    WithdrawalService(WithdrawalStore store, WithdrawalLedgerStore ledger, TenantBalance balance, WithdrawalSettings settings,
                      Destinations destinations, SecretBox box, PlatformTransactionManager txManager) {
        this.store = store;
        this.ledger = ledger;
        this.balance = balance;
        this.settings = settings;
        this.destinations = destinations;
        this.box = box;
        this.tx = new TransactionTemplate(txManager);
    }

    public Summary summary(UUID tenantId) {
        WithdrawalSettings.Values cfg = settings.current();
        TenantBalance.Snapshot b = balance.of(tenantId);
        return new Summary(b.availableCents(), b.pendingCents(), cfg.minCents(), cfg.commissionPct(), PROCESSING_HOURS, store.openOf(tenantId).orElse(null));
    }

    public List<Withdrawal> history(UUID tenantId, int page, int size) { return store.ofTenant(tenantId, page, size); }

    /**
     * Reserva el bruto: la regla de una abierta, el límite diario, la lectura del saldo, la fila, los asientos y el evento van en UNA
     * transacción bajo el bloqueo de la institución, así que dos solicitudes nunca reservan juntas más de lo disponible (spec §8, E9).
     */
    public Withdrawal request(UUID tenantId, UUID userId, long amountCents, WithdrawalMethod method, Destinations.Input input) {
        if (!box.available()) throw new DomainException(ErrorCode.WITHDRAWAL_UNAVAILABLE);   // sin clave maestra seal() lanzaría un 500
        Destination destination = destinations.normalize(method, input);
        WithdrawalSettings.Values cfg = settings.current();
        if (amountCents < cfg.minCents()) {
            throw new DomainException(ErrorCode.WITHDRAWAL_BELOW_MIN, Money.usd(cfg.minCents())).withProperty("minCents", cfg.minCents());
        }
        WithdrawalMath.Split split = WithdrawalMath.split(amountCents, cfg.commissionPct());
        UUID id = UUID.randomUUID();
        byte[] sealed = box.seal(context(tenantId, id), destinations.toJson(destination));   // CPU, fuera de la transacción
        Withdrawal draft = new Withdrawal(id, tenantId, userId, WithdrawalStatus.REQUESTED, split.grossCents(), BigDecimal.valueOf(split.commissionPct()),
                split.commissionCents(), split.netCents(), method, Destinations.hint(destination), null, null, null, null, null, null, null, null);
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            if (store.openOf(tenantId).isPresent()) throw new DomainException(ErrorCode.WITHDRAWAL_OPEN);
            Instant now = Instant.now();
            List<Instant> recent = store.requestTimesSince(tenantId, now.minus(Duration.ofHours(24)));
            if (recent.size() >= REQUESTS_PER_DAY) {
                Instant oldestCounted = recent.get(recent.size() - REQUESTS_PER_DAY);
                long retry = Math.max(1, Duration.between(now, oldestCounted.plus(Duration.ofHours(24))).toSeconds());
                throw new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
            }
            long available = balance.of(tenantId).availableCents();   // bajo el bloqueo: ninguna otra solicitud de la institución escribe a la vez
            if (amountCents > available) {
                throw new DomainException(ErrorCode.WITHDRAWAL_INSUFFICIENT, Money.usd(Math.max(0, available))).withProperty("availableCents", available);
            }
            store.insert(draft, sealed);
            ledger.reserve(draft);
            store.event(id, tenantId, "REQUESTED", TENANT_USER, userId, null);
            return store.byId(id).orElseThrow();
        });
    }

    /** Solo desde REQUESTED (spec §3); devuelve el bruto con un ADJUSTMENT. Una ya cancelada es un no-op; la de otra institución, 404. */
    public Result cancel(UUID tenantId, UUID userId, UUID withdrawalId) {
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            Withdrawal w = store.byId(withdrawalId).filter(x -> x.tenantId().equals(tenantId))
                    .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
            if (w.status() == WithdrawalStatus.CANCELLED) return new Result(w, false);
            if (w.status() != WithdrawalStatus.REQUESTED || !store.cancel(w.id())) throw state();
            ledger.release(w, "cancelado por la institución");
            store.event(w.id(), tenantId, "CANCELLED", TENANT_USER, userId, null);
            return new Result(store.byId(w.id()).orElseThrow(), true);
        });
    }

    /**
     * Destino descifrado para el portal (no es una ruta de la institución). Quien lo llama registra la lectura en la auditoría (Tarea 7).
     * El contexto del cifrado incluye la institución y el retiro: un valor copiado a otra fila u otra institución no se abre.
     */
    public Destination destination(UUID withdrawalId) {
        Withdrawal w = store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        byte[] sealed = store.destinationOf(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!box.available()) throw new DomainException(ErrorCode.WITHDRAWAL_UNAVAILABLE);
        return destinations.fromJson(box.open(context(w.tenantId(), withdrawalId), sealed));
    }

    public TenantBalance.Snapshot balanceOf(UUID tenantId) { return balance.of(tenantId); }

    /** Dato autenticado del cifrado del destino (Q4): liga el valor a su institución y a su retiro. */
    static String context(UUID tenantId, UUID withdrawalId) { return "withdrawal:" + tenantId + ":" + withdrawalId; }

    private static DomainException state() { return new DomainException(ErrorCode.WITHDRAWAL_STATE); }
}
