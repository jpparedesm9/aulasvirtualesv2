package cloud.aulasvirtuales.lms.withdrawal.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SecretBox;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.withdrawal.internal.WithdrawalStore.Withdrawal;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: WithdrawalService
 *
 * Ciclo de vida de un retiro (spec C §3). Cada escritura es una transacción corta cuya primera sentencia es el bloqueo de la
 * institución; relee el estado bajo el bloqueo, decide y escribe la fila, sus asientos y su evento a la vez. Lo que no es de base de
 * datos (validar y cifrar el destino) va antes de abrirla; los avisos, después del commit y sin lanzar nunca (WithdrawalNotifier). Una transición repetida es un no-op.
 * Las rutas de la institución comprueban que el retiro sea suyo (los métodos del almacén filtran solo por id) y responden 404 si no.
 */
@Service
public class WithdrawalService {

    private static final Logger log = LoggerFactory.getLogger(WithdrawalService.class);
    /**
     * Constant: REQUESTS_PER_DAY
     *
     * Solicitudes por institución en 24 h, contando canceladas y rechazadas (R12).
     */
    static final int REQUESTS_PER_DAY = 5;
    /** Compromiso mostrado a la institución: «se procesa en hasta 24 h» (spec C §1). */
    public static final int PROCESSING_HOURS = 24;
    static final String TENANT_USER = "TENANT_USER";
    static final String PLATFORM_USER = "PLATFORM_USER";

    /**
     * Class: Summary
     *
     * Saldo, mínimo, comisión y retiro abierto que ve la institución.
     */
    public record Summary(long availableCents, long pendingCents, long minCents, int commissionPct, int processingHours, Withdrawal open) { }

    /**
     * Class: Result
     *
     * La fila releída y si la llamada cambió algo (una repetición idempotente no avisa ni audita).
     */
    public record Result(Withdrawal withdrawal, boolean changed) { }

    private final WithdrawalStore store;
    private final WithdrawalLedgerStore ledger;
    private final TenantBalance balance;
    private final WithdrawalSettings settings;
    private final Destinations destinations;
    private final SecretBox box;
    private final WithdrawalNotifier notifier;
    private final PlatformSettings platformSettings;
    private final TransactionTemplate tx;

    WithdrawalService(WithdrawalStore store, WithdrawalLedgerStore ledger, TenantBalance balance, WithdrawalSettings settings,
                      Destinations destinations, SecretBox box, WithdrawalNotifier notifier, PlatformSettings platformSettings,
                      PlatformTransactionManager txManager) {
        this.store = store;
        this.ledger = ledger;
        this.balance = balance;
        this.settings = settings;
        this.destinations = destinations;
        this.box = box;
        this.notifier = notifier;
        this.platformSettings = platformSettings;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: summary
     *
     * Lo que ve la institución antes de retirar: saldo disponible y pendiente, mínimo, comisión, horas de proceso y el retiro abierto si lo hay.
     */
    public Summary summary(UUID tenantId) {
        WithdrawalSettings.Values cfg = settings.current(tenantId);
        TenantBalance.Snapshot b = balance.of(tenantId);
        return new Summary(b.availableCents(), b.pendingCents(), cfg.minCents(), cfg.commissionPct(), PROCESSING_HOURS, store.openOf(tenantId).orElse(null));
    }

    /**
     * Function: history
     *
     * Historial de retiros de la institución, paginado.
     */
    public List<Withdrawal> history(UUID tenantId, int page, int size) { return store.ofTenant(tenantId, page, size); }

    /**
     * Reserva el bruto: la regla de una abierta, el límite diario, la lectura del saldo, la fila, los asientos y el evento van en UNA
     * transacción bajo el bloqueo de la institución, así que dos solicitudes nunca reservan juntas más de lo disponible (spec §8, E9).
     * {@code expectedCommissionPct} es la comisión que la vista previa le mostró a la institución: si ya no es la vigente responde
     * WITHDRAWAL_TERMS_CHANGED (409, con la comisión y el mínimo vigentes) sin reservar nada (F3). Se compara con la misma lectura de los
     * ajustes con la que se calcula la división, así que lo congelado es siempre lo que la institución confirmó.
     *
     * Parameters:
     *
     *    tenantId              - Institución que retira.
     *    userId                - Usuario que solicita.
     *    amountCents           - Bruto pedido, al menos el mínimo vigente y no más que lo disponible.
     *    expectedCommissionPct - Comisión que la vista previa le mostró; debe ser la vigente.
     *    method                - Método de pago (PayPal o cuenta bancaria).
     *    input                 - Datos del destino, sin validar; se normalizan y se cifran antes de abrir la transacción.
     *
     * Returns:
     *
     *    El retiro creado en estado REQUESTED.
     *
     * Throws:
     *
     *    DomainException - {@code WITHDRAWAL_UNAVAILABLE} sin clave maestra; {@code WITHDRAWAL_TERMS_CHANGED} (409) si la comisión
     *    cambió; {@code WITHDRAWAL_BELOW_MIN}; {@code WITHDRAWAL_OPEN} si ya hay una abierta; {@code RATE_LIMITED} al pasar 5 solicitudes en
     *    24 h; {@code WITHDRAWAL_INSUFFICIENT} si el importe supera lo disponible.
     */
    public Withdrawal request(UUID tenantId, UUID userId, long amountCents, BigDecimal expectedCommissionPct, WithdrawalMethod method,
                              Destinations.Input input) {
        if (!box.available()) throw new DomainException(ErrorCode.WITHDRAWAL_UNAVAILABLE);   // sin clave maestra seal() lanzaría un 500
        Destination destination = destinations.normalize(method, input);
        WithdrawalSettings.Values cfg = settings.current(tenantId);
        if (expectedCommissionPct == null || expectedCommissionPct.compareTo(BigDecimal.valueOf(cfg.commissionPct())) != 0) {
            throw new DomainException(ErrorCode.WITHDRAWAL_TERMS_CHANGED, cfg.commissionPct())
                    .withProperty("commissionPct", cfg.commissionPct()).withProperty("minCents", cfg.minCents());
        }
        if (amountCents < cfg.minCents()) {
            throw new DomainException(ErrorCode.WITHDRAWAL_BELOW_MIN, Money.usd(cfg.minCents())).withProperty("minCents", cfg.minCents());
        }
        WithdrawalMath.Split split = WithdrawalMath.split(amountCents, cfg.commissionPct());
        UUID id = UUID.randomUUID();
        byte[] sealed = box.seal(context(tenantId, id), destinations.toJson(destination));   // CPU, fuera de la transacción
        Withdrawal draft = new Withdrawal(id, tenantId, userId, WithdrawalStatus.REQUESTED, split.grossCents(), BigDecimal.valueOf(split.commissionPct()),
                split.commissionCents(), split.netCents(), method, Destinations.hint(destination), null, null, null, null, null, null, null, null);
        Withdrawal created = tx.execute(s -> {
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
        notifier.requested(created);   // tras el commit: un aviso nunca deshace la reserva
        return created;
    }

    /**
     * Function: cancel
     *
     * Solo desde REQUESTED (spec §3); devuelve el bruto con un ADJUSTMENT. Una ya cancelada es un no-op; la de otra institución, 404.
     *
     * Parameters:
     *
     *    tenantId     - Institución del solicitante.
     *    userId       - Usuario que cancela.
     *    withdrawalId - Retiro a cancelar.
     *
     * Returns:
     *
     *    La fila releída y si la llamada cambió algo.
     *
     * Throws:
     *
     *    DomainException - 404 si no existe o es de otra institución; {@code WITHDRAWAL_STATE} si ya no está en REQUESTED.
     */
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
     * Function: approve
     *
     * REQUESTED → APPROVED. Aprobar no mueve saldo (R5): el bruto ya quedó reservado al solicitar; pero se niega si el saldo disponible es negativo. Marcar pagada nunca depende del saldo.
     *
     * Parameters:
     *
     *    withdrawalId - Retiro a aprobar.
     *    actor        - Superadministrador que aprueba.
     *
     * Returns:
     *
     *    La fila releída; {@code changed} es falso si ya estaba aprobada.
     *
     * Throws:
     *
     *    DomainException - {@code WITHDRAWAL_STATE} si no está en REQUESTED; {@code WITHDRAWAL_BALANCE_NEGATIVE} si el saldo disponible es negativo.
     */
    public Result approve(UUID withdrawalId, UUID actor) {
        Result r = locked(withdrawalId, w -> {
            if (w.status() == WithdrawalStatus.APPROVED) return new Result(w, false);
            if (w.status() != WithdrawalStatus.REQUESTED) throw state();
            // El saldo se revalida bajo el bloqueo: un reembolso o disputa posterior a la solicitud pudo dejarlo negativo (la reserva ya está descontada).
            long available = balance.of(w.tenantId()).availableCents();
            if (available < 0) throw new DomainException(ErrorCode.WITHDRAWAL_BALANCE_NEGATIVE, Money.usd(available)).withProperty("availableCents", available);
            if (!store.approve(w.id(), actor)) throw state();
            store.event(w.id(), w.tenantId(), "APPROVED", PLATFORM_USER, actor, null);
            return reread(w.id());
        });
        if (r.changed()) notifier.approved(r.withdrawal());
        return r;
    }

    /**
     * Function: reject
     *
     * REQUESTED o APPROVED → REJECTED con motivo; devuelve el bruto congelado con un ADJUSTMENT (una sola vez: el estado se relee bajo el
     * bloqueo, el UPDATE es condicionado y el único {@code (withdrawal_id, kind)} lo respalda). Desde APPROVED es el «fallo de pago».
     *
     * Parameters:
     *
     *    withdrawalId - Retiro a rechazar.
     *    actor        - Superadministrador que rechaza.
     *    reason       - Motivo, de 1 a 500 caracteres tras recortarlo.
     *
     * Returns:
     *
     *    La fila releída; {@code changed} es falso si ya estaba rechazada.
     *
     * Throws:
     *
     *    DomainException - 422 si el motivo falta o es demasiado largo; {@code WITHDRAWAL_STATE} si ya no está abierta.
     */
    public Result reject(UUID withdrawalId, UUID actor, String reason) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty() || why.length() > 500) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "reason");
        Result r = locked(withdrawalId, w -> {
            if (w.status() == WithdrawalStatus.REJECTED) return new Result(w, false);
            if (!w.status().open() || !store.reject(w.id(), actor, why)) throw state();
            ledger.release(w, "rechazado");
            store.event(w.id(), w.tenantId(), "REJECTED", PLATFORM_USER, actor, why);
            return reread(w.id());
        });
        if (r.changed()) notifier.rejected(r.withdrawal());
        return r;
    }

    /**
     * Function: markPaid
     *
     * APPROVED → PAID con la referencia del pago externo; no toca el libro mayor (la reserva ya asentó WITHDRAWAL). Repetir
     * con la misma referencia es un no-op; con otra, 409. Una referencia ya usada por otro retiro es 409 (el único global la respalda
     * entre instituciones, que no comparten bloqueo: si otra institución la confirma entre la consulta y el UPDATE, el único salta y
     * también responde 409, F8). La referencia se normaliza antes de validarla y compararla (recortada y en mayúsculas, F4): «abc-123» y
     * «ABC-123» son la misma; se guarda normalizada.
     *
     * Parameters:
     *
     *    withdrawalId - Retiro pagado.
     *    actor        - Superadministrador que lo marca.
     *    reference    - Referencia del pago externo, de 1 a 120 caracteres.
     *
     * Returns:
     *
     *    La fila releída; {@code changed} es falso en una repetición con la misma referencia.
     *
     * Throws:
     *
     *    DomainException - 422 si la referencia no es válida; {@code WITHDRAWAL_STATE} si no está APPROVED o ya está pagada con otra
     *    referencia; 409 si la referencia ya la usa otro retiro.
     */
    public Result markPaid(UUID withdrawalId, UUID actor, String reference) {
        String ref = reference == null ? "" : reference.strip().toUpperCase(Locale.ROOT);
        if (ref.isEmpty() || ref.length() > 120) throw new DomainException(ErrorCode.VALIDATION).withProperty("field", "reference");
        Result r;
        try {
            r = locked(withdrawalId, w -> {
                if (w.status() == WithdrawalStatus.PAID) {
                    if (ref.equals(w.paidReference())) return new Result(w, false);
                    throw state();
                }
                if (w.status() != WithdrawalStatus.APPROVED) throw state();
                if (store.referenceTaken(ref)) throw referenceTaken();
                if (!store.markPaid(w.id(), actor, ref)) throw state();
                store.event(w.id(), w.tenantId(), "PAID", PLATFORM_USER, actor, ref);
                return reread(w.id());
            });
        } catch (DuplicateKeyException e) {
            // Fuera de la transacción ya revertida: tras el error, la conexión no admite más sentencias en esa transacción.
            if (String.valueOf(e.getMessage()).contains("withdrawal_paid_reference")) throw referenceTaken();
            throw e;
        }
        if (r.changed()) notifier.paid(r.withdrawal());
        return r;
    }

    /**
     * Function: locked
     *
     * Lee la institución sin bloqueo (solo para saber qué bloquear: un retiro nunca cambia de institución), abre la transacción, toma el
     * bloqueo de la institución como primera sentencia y relee la fila ya bajo él antes de decidir. Así una cancelación de la institución
     * y una transición del portal sobre el mismo retiro se serializan: la segunda ve el estado que dejó la primera.
     */
    private Result locked(UUID withdrawalId, Function<Withdrawal, Result> body) {
        UUID tenantId = store.byId(withdrawalId).map(Withdrawal::tenantId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        return tx.execute(s -> {
            store.lockTenant(tenantId);
            return body.apply(store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND)));
        });
    }

    /**
     * Function: reread
     *
     * Relee la fila tras una transición y la devuelve con {@code changed} verdadero.
     */
    private Result reread(UUID withdrawalId) { return new Result(store.byId(withdrawalId).orElseThrow(), true); }

    private static DomainException referenceTaken() {
        return new DomainException(ErrorCode.CONFLICT).withMessageKey("error.withdrawal.reference-taken");
    }

    /**
     * Enum: DestinationIssue
     *
     * Por qué no hay destino en claro (F1). Nunca lleva el texto de la excepción.
     */
    public enum DestinationIssue {
        /** Este proceso no tiene {@code SETTINGS_MASTER_KEY}. */
        WITHDRAWAL_UNAVAILABLE,
        /** {@code open()} falló: otra clave maestra, otro contexto o el valor alterado. */
        DESTINATION_UNREADABLE
    }

    /**
     * Class: DestinationRead
     *
     * Resultado de descifrar el destino: el destino o el motivo por el que no se pudo (uno de los dos es nulo).
     */
    public record DestinationRead(Destination destination, DestinationIssue issue) {
        public boolean readable() { return destination != null; }

        @Override
        public String toString() { return "DestinationRead[" + (issue == null ? "readable" : issue) + ", redacted]"; }
    }

    /**
     * Function: destination
     *
     * Destino descifrado, SIN auditar: de paquete a propósito para que la capa web solo llegue a él por {@link #readDestination}, que
     * registra cada lectura. El contexto del cifrado incluye la institución y el retiro: un valor copiado a otra fila u otra institución
     * no se abre. Un destino que no se puede abrir no es un 500 (F1): es un resultado tipado, para que el portal siga viendo el retiro y
     * pueda rechazarlo y liberar el bruto. El registro solo nombra el retiro y la clase de la excepción, nunca su texto ni el dato.
     */
    DestinationRead destination(UUID withdrawalId) {
        Withdrawal w = store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        byte[] sealed = store.destinationOf(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (!box.available()) {
            log.warn("Withdrawal destination not readable: no master key (withdrawal={})", withdrawalId);
            return new DestinationRead(null, DestinationIssue.WITHDRAWAL_UNAVAILABLE);
        }
        try {
            return new DestinationRead(destinations.fromJson(box.open(context(w.tenantId(), withdrawalId), sealed)), null);
        } catch (RuntimeException e) {   // GCM: IllegalStateException; un JSON inesperado: excepción de Jackson
            log.warn("Withdrawal destination not readable (withdrawal={}, cause={})", withdrawalId, e.getClass().getSimpleName());
            return new DestinationRead(null, DestinationIssue.DESTINATION_UNREADABLE);
        }
    }

    /**
     * Function: readDestination
     *
     * Lectura en claro del destino por una persona del portal (spec §10 E5, F7): descifra y, antes de devolverlo, deja la lectura en
     * {@code withdrawal_event} (DESTINATION_READ) y en {@code platform_audit} en UNA transacción corta, sin el destino. Si cualquiera de
     * las dos escrituras falla, el llamante recibe el error y nunca los datos. Un intento que no pudo descifrar también se registra, con
     * detalle {@code unreadable} o {@code unavailable} (F1). Solo para el portal (PLATFORM_ADMIN en el host de la plataforma);
     * {@code actor} es siempre la persona autenticada.
     *
     * Parameters:
     *
     *    withdrawalId - Retiro cuyo destino se lee.
     *    actor        - Persona autenticada del portal; nunca nulo.
     *
     * Returns:
     *
     *    El destino o el motivo por el que no se pudo descifrar.
     *
     * Throws:
     *
     *    DomainException - {@code FORBIDDEN} si no hay actor; 404 si el retiro no existe.
     */
    public DestinationRead readDestination(UUID withdrawalId, UUID actor) {
        if (actor == null) throw new DomainException(ErrorCode.FORBIDDEN);
        Withdrawal w = store.byId(withdrawalId).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        DestinationRead read = destination(withdrawalId);
        String issue = read.issue() == null ? null : read.issue() == DestinationIssue.WITHDRAWAL_UNAVAILABLE ? "unavailable" : "unreadable";
        tx.executeWithoutResult(s -> {
            store.event(w.id(), w.tenantId(), "DESTINATION_READ", PLATFORM_USER, actor, issue);
            platformSettings.recordAudit(actor, "withdrawal.destination.read", null,
                    "withdrawal=" + w.id() + " tenant=" + w.tenantId() + (issue == null ? "" : " " + issue));
        });
        return read;
    }

    public TenantBalance.Snapshot balanceOf(UUID tenantId) { return balance.of(tenantId); }

    /**
     * Function: context
     *
     * Dato autenticado del cifrado del destino (Q4): liga el valor a su institución y a su retiro.
     */
    static String context(UUID tenantId, UUID withdrawalId) { return "withdrawal:" + tenantId + ":" + withdrawalId; }

    private static DomainException state() { return new DomainException(ErrorCode.WITHDRAWAL_STATE); }
}
