package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Annulment;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.RegisterOutcome;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Registration;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxProperties;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore;
import cloud.aulasvirtuales.lms.pagoplux.internal.SettlementService;
import cloud.aulasvirtuales.lms.pagoplux.internal.SettlementService.Settlement;
import cloud.aulasvirtuales.lms.pagoplux.internal.TransactionIds;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.CandidateIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.DiscardBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.InboxView;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.LinkBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.LinkResult;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.NoticeKind;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.OtherStateNotice;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.RegisterBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.RegisterResult;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.ReviewBody;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.ReviewIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.StuckIntent;
import cloud.aulasvirtuales.lms.pagoplux.internal.web.PagoPluxInboxDtos.UnmatchedEvent;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Class: PlatformPagoPluxInboxController
 *
 * Bandeja «PagoPlux» del portal (spec 2026-11-18 §8): avisos sin casar (con sus pedidos candidatos), pedidos en {@code REVIEW}, pedidos
 * atascados en {@code CLAIMED} o {@code SETTLING} y avisos con un estado distinto de {@code PAGADO} (más la cuarentena de avisos
 * ilegibles), con las acciones «Vincular a pedido» (revalida el monto y liquida), «Descartar con nota» (un aviso real sin casar),
 * «Liberar transacción» (un pedido que tomó la transacción de otro pagador la suelta y el aviso vuelve a la bandeja para vincularlo al
 * pedido correcto), «Registrar aviso» (una fila de cuarentena {@code PAGADO} se convierte, con el id y el importe que la persona lee en
 * el panel de PagoPlux, en un aviso sin casar que «Vincular a pedido» liquida; por sí sola no concede nada), «Anular registro» (ola 3:
 * deshace un aviso registrado a mano que aún no se vinculó y reabre su fila de cuarentena, para registrarlo de nuevo con los datos
 * correctos: corregir es anular y registrar otra vez; «Descartar con nota» no vale para él), «Descartar fila de cuarentena» (ola 3: cierra
 * con una nota una fila sin resolver que no es un cobro real) y «Enviar a revisión» (un pedido {@code CLAIMED} atascado pasa a
 * {@code REVIEW} con una nota y deja de bloquear su referencia; desde ahí se puede liberar). Las listas de atascados y de otro estado solo
 * tienen sus acciones propias: un {@code CLAIMED} atascado se envía a revisión; una fila de cuarentena se descarta con una nota y, si es
 * {@code PAGADO}, se registra; un {@code SETTLING} atascado y los avisos guardados con otro estado son de solo lectura. Solo PLATFORM_ADMIN,
 * con el mismo cableado condicional que los ajustes; cada acción queda en {@code platform_audit} con ids y desenlace, nunca la nota ni
 * importes ni datos del pagador (un 4xx sale antes de tocar nada y no se audita).
 */
@RestController
@RequestMapping("/api/platform/pagoplux/inbox")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPagoPluxInboxController {

    /** Filas de cada lista de la bandeja: es una cola de trabajo, no un historial. */
    static final int LIMIT = 100;
    static final int NOTE_MAX = 500;
    /**
     * Antigüedad máxima, en días, de los AVISOS GUARDADOS que lista «Avisos con otro estado» (cola de trabajo, no historial). No rige para
     * la cuarentena: PagoPlux recibió un 200 y no reintenta, así que esa fila es el único rastro de un aviso que no se aplicó y no caduca
     * con la edad (no se corta a los 14 días). Desde la ola 3 una fila se puede descartar con una nota: entonces sale de la lista, pero
     * solo por una decisión de una persona de la plataforma, auditada y con la nota guardada en la fila; nunca se pierde en silencio.
     */
    static final int OTHER_STATES_DAYS = 14;

    private final SettlementService settlement;
    private final PagoPluxEventStore events;
    private final PaymentIntentStore intents;
    private final PlatformSettings settings;
    private final TenantLookup tenants;
    private final PagoPluxProperties props;

    public PlatformPagoPluxInboxController(SettlementService settlement, PagoPluxEventStore events, PaymentIntentStore intents, PlatformSettings settings,
                                           TenantLookup tenants, PagoPluxProperties props) {
        this.settlement = settlement;
        this.events = events;
        this.intents = intents;
        this.settings = settings;
        this.tenants = tenants;
        this.props = props;
    }

    @GetMapping
    public InboxView inbox() {
        Map<UUID, Optional<String>> slugs = new HashMap<>();
        List<UnmatchedEvent> unmatched = events.unmatched(LIMIT).stream()
                .map(e -> UnmatchedEvent.of(e, settlement.inboxCandidates(e).stream().map(i -> CandidateIntent.of(i, slug(slugs, i.tenantId()))).toList()))
                .toList();
        List<ReviewIntent> review = intents.inReview(LIMIT).stream().map(i -> ReviewIntent.of(i, slug(slugs, i.tenantId()))).toList();
        Instant now = Instant.now();
        List<StuckIntent> stuck = intents.stuck(now.minus(props.stuckClaimedAfter()), now.minus(props.stuckSettlingAfter()), LIMIT).stream()
                .map(i -> StuckIntent.of(i, slug(slugs, i.tenantId()))).toList();
        return new InboxView(unmatched, review, stuck, otherStates(now));
    }

    /**
     * «Avisos con otro estado» (ola 1, R2; ola 2, R7): los avisos guardados con estado distinto de {@code PAGADO} de los últimos
     * {@value #OTHER_STATES_DAYS} días (solo lectura) más las filas de cuarentena sin resolver de CUALQUIER fecha (acciones «Registrar
     * aviso» si son {@code PAGADO} y «Descartar fila», ola 3: una descartada o registrada sale de la lista), juntos y a lo sumo
     * {@value #LIMIT}. Van primero las filas de cuarentena con estado {@code PAGADO} (dinero recibido que nunca se aplicó; solo se descartan
     * con una nota explícita y no deben perderse bajo una ráfaga de basura más nueva; una a la que se anuló su registro vuelve aquí, arriba,
     * con su fecha de recepción original), la más reciente primero, y después todo lo demás, la más reciente primero.
     *
     * Cada fuente se pide con su propio tope y en un orden que es el de esta lista restringido a ella (los avisos guardados, del más
     * reciente al más antiguo; la cuarentena, con las {@code PAGADO} primero y después por fecha: {@link PagoPluxEventStore#quarantined}).
     * Por eso el corte conjunto nunca pierde una fila que deba quedar por delante de otra que se queda: si una fuente deja fuera una fila, ya
     * hay {@value #LIMIT} filas de esa misma fuente por delante de ella, y entonces tampoco cabría en el corte conjunto. En particular, las
     * {@code PAGADO} sin resolver (hasta {@value #LIMIT}, las más recientes si hubiera más) abren siempre el resultado de la consulta de
     * cuarentena y por tanto la lista, y una cuarentena antigua solo entra si hay sitio: nunca desplaza a una fila más nueva ni a una fijada.
     */
    private List<OtherStateNotice> otherStates(Instant now) {
        Instant since = now.minus(Duration.ofDays(OTHER_STATES_DAYS));
        return Stream.concat(events.otherStates(since, LIMIT).stream().map(OtherStateNotice::of), events.quarantined(LIMIT).stream().map(OtherStateNotice::of))
                .sorted(Comparator.comparing((OtherStateNotice n) -> !pinned(n)).thenComparing(OtherStateNotice::receivedAt, Comparator.reverseOrder())
                        .thenComparing(OtherStateNotice::id))
                .limit(LIMIT).toList();
    }

    /** ¿Va fijada arriba (R7)? Una fila de cuarentena cuyo estado es exactamente {@code PAGADO}; una sin estado (nulo) no. */
    private static boolean pinned(OtherStateNotice n) { return n.kind() == NoticeKind.QUARANTINE && PagoPluxEventStore.PINNED_STATE.equals(n.state()); }

    @PostMapping("/events/{eventId}/link")
    public LinkResult link(@PathVariable UUID eventId, @Valid @RequestBody LinkBody body) {
        UUID actor = actor();
        Settlement s;
        try {
            s = settlement.linkFromInbox(eventId, body.intentId(), actor);
        } catch (RuntimeException e) {
            // un 4xx sale antes de tocar nada (no hay desenlace que auditar); otro fallo llega con el aviso ya casado y el pedido en
            // liquidación (el reintento la completa): queda constancia de quién lo vinculó
            if (!(e instanceof DomainException d && d.code().status().is4xxClientError())) {
                settings.recordAudit(actor, "pagoplux.inbox.link", null, ids(eventId, body.intentId()) + " status=ERROR");
            }
            throw e;
        }
        settings.recordAudit(actor, "pagoplux.inbox.link", null, ids(eventId, body.intentId()) + " status=" + s.status());
        return new LinkResult(s.intentId(), s.eventId(), s.status());
    }

    /**
     * «Descartar con nota» un aviso real sin casar. 404 si no existe; 409 si no está en la bandeja o es un aviso registrado a mano y aún
     * abierto (ese se anula: {@link #annul}).
     */
    @PostMapping("/events/{eventId}/discard")
    @ResponseStatus(HttpStatus.OK)
    public void discard(@PathVariable UUID eventId, @RequestBody DiscardBody body) {
        UUID actor = actor();
        String note = clean(body == null ? null : body.note());
        settlement.discardFromInbox(eventId, note, actor);
        settings.recordAudit(actor, "pagoplux.inbox.discard", null, "event=" + eventId);
    }

    /**
     * «Registrar aviso» (ola 2): una fila de cuarentena {@code PAGADO} sin resolver pasa a ser un aviso abierto y sin casar. 422 con la
     * propiedad {@code field} ({@code transactionId}, {@code amountCents} o {@code note}), nunca el valor; 404 si la fila no existe;
     * 409 si ya está resuelta o su estado no es {@code PAGADO}. Si ya había un aviso de esa transacción responde 200 con
     * {@code created=false} y el id del existente. Auditoría: ids y desenlace.
     */
    @PostMapping("/quarantine/{quarantineId}/register")
    public RegisterResult register(@PathVariable UUID quarantineId, @RequestBody RegisterBody body) {
        UUID actor = actor();
        RegisterBody b = body == null ? new RegisterBody(null, null, null) : body;
        String transactionId = transactionId(b.transactionId());
        int amountCents = amountCents(b.amountCents());
        String note = clean(b.note());
        Registration r = settlement.registerFromQuarantine(quarantineId, transactionId, amountCents, note, actor);
        boolean created = r.outcome() == RegisterOutcome.REGISTERED;
        settings.recordAudit(actor, "pagoplux.inbox.register", null, "quarantine=" + quarantineId + " event=" + r.eventId() + " created=" + created);
        return new RegisterResult(r.eventId(), created);
    }

    /**
     * «Anular registro» (ola 3, R1, R2 y R8): deshace un aviso que «Registrar aviso» creó y que sigue abierto y sin casar: lo borra y reabre su
     * fila de cuarentena (que vuelve fijada arriba, con su fecha original) para registrarla de nuevo con los datos correctos. Sin cuerpo y
     * sin respuesta (200). 404 si el aviso no existe (también el segundo de dos anulaciones simultáneas: ya no está); 409 si no se puede
     * anular y sigue intacto: casado con un pedido, cerrado, real del webhook o sin fila de origen. Auditoría solo si se anuló: los ids del
     * aviso y de la fila, nunca la nota ni el importe.
     */
    @PostMapping("/events/{eventId}/annul")
    @ResponseStatus(HttpStatus.OK)
    public void annul(@PathVariable UUID eventId) {
        UUID actor = actor();
        Annulment a = settlement.annulRegisteredFromInbox(eventId, actor);
        settings.recordAudit(actor, "pagoplux.inbox.annul", null, "event=" + eventId + " quarantine=" + a.quarantineId());
    }

    /**
     * «Descartar fila de cuarentena» (ola 3, R4 y R8): cierra con una nota una fila sin resolver (de cualquier estado y motivo) que no
     * corresponde a un cobro real; nunca crea un aviso ni toca pedidos. 422 con {@code field=note} (misma regla que «Descartar»; antes de
     * buscar la fila, así que también si no existe), nunca el valor; 404 si la fila no existe; 409 si ya estaba resuelta (registrada,
     * descartada o cerrada a mano). La nota solo se guarda en la tabla: ni la API ni la auditoría (el id de la fila) la exponen.
     */
    @PostMapping("/quarantine/{quarantineId}/discard")
    @ResponseStatus(HttpStatus.OK)
    public void discardQuarantine(@PathVariable UUID quarantineId, @RequestBody DiscardBody body) {
        UUID actor = actor();
        String note = clean(body == null ? null : body.note());
        settlement.discardQuarantineFromInbox(quarantineId, note, actor);
        settings.recordAudit(actor, "pagoplux.inbox.discard-quarantine", null, "quarantine=" + quarantineId);
    }

    /**
     * «Enviar a revisión» (ola 2, R6): un pedido {@code CLAIMED} atascado pasa a {@code REVIEW} con la nota de la persona. 422 con la
     * propiedad {@code field=note} (misma regla que «Descartar»), nunca el valor; 404 si el pedido no existe; 409 si no es un
     * {@code CLAIMED} atascado (un {@code SETTLING} o un {@code PAID} nunca retroceden). Auditoría: solo el id del pedido, nunca la nota.
     */
    @PostMapping("/intents/{intentId}/review")
    @ResponseStatus(HttpStatus.OK)
    public void sendToReview(@PathVariable UUID intentId, @RequestBody ReviewBody body) {
        UUID actor = actor();
        String note = clean(body == null ? null : body.note());
        settlement.sendToReviewFromInbox(intentId, note, actor);
        settings.recordAudit(actor, "pagoplux.inbox.review", null, "intent=" + intentId);
    }

    @PostMapping("/intents/{intentId}/release")
    @ResponseStatus(HttpStatus.OK)
    public void release(@PathVariable UUID intentId) {
        UUID actor = actor();
        settlement.releaseFromInbox(intentId, actor);
        settings.recordAudit(actor, "pagoplux.inbox.release", null, "intent=" + intentId);
    }

    /** El slug de la institución (nulo si ya no existe), una consulta por institución en cada lectura de la bandeja. */
    private String slug(Map<UUID, Optional<String>> cache, UUID tenantId) {
        return cache.computeIfAbsent(tenantId, id -> tenants.byId(id).map(TenantInfo::slug)).orElse(null);
    }

    private static String ids(UUID eventId, UUID intentId) { return "event=" + eventId + " intent=" + intentId; }

    /** Nota obligatoria de 1 a {@value #NOTE_MAX} caracteres, sin caracteres de control ni de dirección (como las notas de retiros). */
    static String clean(String value) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty() || v.length() > NOTE_MAX || hasHiddenCharacters(v, false)) throw invalid("note");
        return v;
    }

    /**
     * El {@code id_transaccion} que teclea la persona (R5): como el del reclamo ({@link TransactionIds#normalize}: sin espacios alrededor, de 1
     * a {@value TransactionIds#MAX} caracteres) y además sin caracteres de control ni de formato Unicode (p. ej. un espacio de ancho cero),
     * que no se ven y harían que la transacción no coincida con la del pedido ni con la del panel de PagoPlux.
     */
    static String transactionId(String value) {
        String v = TransactionIds.normalize(value);
        if (v == null || hasHiddenCharacters(v, true)) throw invalid("transactionId");
        return v;
    }

    /**
     * El importe tecleado, en centavos: un entero de 1 a {@link Integer#MAX_VALUE}. Llega como {@link BigDecimal} para no truncar un
     * decimal ({@code 12.9}) ni dejar que uno fuera del rango del {@code int} ({@code 3000000000}) salga como un 400 del framework: ambos
     * son 422 con {@code field=amountCents}. {@code 12.0} es el entero 12 y se acepta.
     */
    static int amountCents(BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.stripTrailingZeros().scale() > 0 || value.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
            throw invalid("amountCents");
        }
        return value.intValueExact();
    }

    /**
     * ¿Lleva {@code v} caracteres de control, separadores de línea o de párrafo o marcas de dirección (embebido, anulación y aislamiento)?
     * Con {@code alsoFormat}, también cualquier otro carácter de formato Unicode (espacio de ancho cero, marca de orden de bytes, guion
     * blando...). La nota no lo pide (sigue aceptando, p. ej., el unidor de ancho cero de los emoji compuestos); un id, que se compara por
     * su texto exacto, sí.
     */
    private static boolean hasHiddenCharacters(String v, boolean alsoFormat) {
        for (int i = 0; i < v.length(); ) {
            int cp = v.codePointAt(i);
            int type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                    || (cp >= 0x202A && cp <= 0x202E) || (cp >= 0x2066 && cp <= 0x2069) || (alsoFormat && type == Character.FORMAT)) {
                return true;
            }
            i += Character.charCount(cp);
        }
        return false;
    }

    private static DomainException invalid(String field) { return new DomainException(ErrorCode.VALIDATION).withProperty("field", field); }

    /** Defensa en profundidad: además de PLATFORM_ADMIN, el principal tiene que ser una persona de la plataforma. */
    private static UUID actor() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.PLATFORM || p.userId() == null) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
