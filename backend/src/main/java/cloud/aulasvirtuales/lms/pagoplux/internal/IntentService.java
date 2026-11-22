package cloud.aulasvirtuales.lms.pagoplux.internal;

import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.pagoplux.PayerData;
import cloud.aulasvirtuales.lms.pagoplux.PayerRules;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.Quote;
import cloud.aulasvirtuales.lms.pagoplux.PaymentPurposeHandler.QuoteRequest;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Class: IntentService
 *
 * Creation of payment orders and querying of their status (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.2 and §4.4). The
 * amount and description are fixed by the server with the quote of the purpose's consumer ({@link PaymentPurposeHandler#quote}); of the
 * payer only the identification's HMAC is stored (name, phone, address and email travel in the response and the browser passes them to the
 * Paybox). Without its own transaction: each consumer's quote and the order's write open their own.
 */
@Service
public class IntentService {
    private static final Logger log = LoggerFactory.getLogger(IntentService.class);

    /** Fallback description: the column does not allow empty and the Paybox needs one. */
    static final String FALLBACK_DESCRIPTION = "Aulas Virtuales";

    /**
     * Class: CreateIntent
     *
     * Order to create an order. {@code userId} is null in the public membership sign-up (there is no session).
     */
    public record CreateIntent(UUID tenantId, UUID userId, String purpose, String ref, Payer payer) { }

    /**
     * Class: Payer
     *
     * Payer's billing data. It is never persisted, except the identification's HMAC.
     */
    public record Payer(String identification, String name, String phone, String address, String email) { }

    /**
     * Class: IntentCreated
     *
     * Creation response. {@code data} is what the browser passes to the Paybox's {@code Data.init}; {@code environment} is {@code sandbox}
     * or {@code prod}.
     */
    public record IntentCreated(UUID intentId, Map<String, Object> data, Scripts scripts, String environment) { }

    /**
     * Class: Scripts
     *
     * The two script addresses the browser must load (jQuery and the environment's Paybox).
     */
    public record Scripts(String jquery, String paybox) { }

    /**
     * Class: IntentView
     *
     * What the browser can see of an order: id, status, purpose and note.
     */
    public record IntentView(UUID id, String status, String purpose, String note) { }

    private final PagoPluxStatus status;
    private final PagoPluxConfigProvider config;
    private final PagoPluxProperties props;
    private final IdentificationHasher hasher;
    private final PaymentIntentStore intents;
    private final ObjectProvider<PaymentPurposeHandler> handlers;

    public IntentService(PagoPluxStatus status, PagoPluxConfigProvider config, PagoPluxProperties props, IdentificationHasher hasher,
                         PaymentIntentStore intents, ObjectProvider<PaymentPurposeHandler> handlers) {
        this.status = status;
        this.config = config;
        this.props = props;
        this.hasher = hasher;
        this.intents = intents;
        this.handlers = handlers;
    }

    /**
     * Function: create
     *
     * Canonicalizes the reference with the purpose's consumer ({@link PaymentPurposeHandler#canonicalRef}; if malformed, its 422 without
     * touching any cap), quotes with it (409/404 from its validation are propagated as is) and stores the {@code PENDING} order with the
     * canonical reference. 503 {@code PAGOPLUX_NOT_CONFIGURED} if PagoPlux is not active and complete; 422 if the identification is not a
     * valid natural-person cédula or RUC, if after sanitizing the name, address or phone are empty, or if the email is left without one
     * side of the at-sign or the sanitizing alters it (it removed, collapsed or cut something) ({@code payer.name}, {@code payer.address},
     * {@code payer.phone}, {@code payer.email}: the Paybox requires them; the email is not silently corrected, because
     * {@code o&brien@x.com} would arrive as {@code obrien@x.com}, perhaps another mailbox; the error does not echo any value; the problem's
     * {@code field} property names the field, also {@code payer.identification}) or nobody handles the purpose; 409
     * {@code PAYMENT_IN_PROGRESS} with the {@code intentId} property if there is already a {@code CLAIMED} or {@code SETTLING} order of the
     * same institution, purpose and canonical reference created in the last 24 h (it goes before the caps: it spends no quota and leaves no
     * row; {@code PENDING} does not block); 429 {@code RATE_LIMITED} if the institution already created its cap of orders in the last hour
     * (the cap goes before quoting: a throttled order does not call the consumer or leave a row).
     *
     * Parameters:
     *
     *    cmd - Institution, user (null in the public sign-up), purpose, reference and payer data.
     *
     * Returns:
     *
     *    The order id and what the browser needs to open the Paybox.
     *
     * Throws:
     *
     *    DomainException - The codes above. A purpose that quotes a non-positive amount throws {@code IllegalStateException}.
     */
    public IntentCreated create(CreateIntent cmd) {
        if (!status.enabled()) throw new DomainException(ErrorCode.PAGOPLUX_NOT_CONFIGURED);
        PagoPluxConfig cfg = config.current();
        // the configuration may have changed between the two reads: without it complete there is no email or establishment name for the
        // Paybox
        if (!cfg.ready()) throw new DomainException(ErrorCode.PAGOPLUX_NOT_CONFIGURED);
        // the Paybox requires the payer's free-form data: what will remain after sanitizing is validated (the same one the data constructor
        // applies), not what arrived, and before counting a cap or writing anything
        PayerData valid = PayerRules.validated(new PayerData(cmd.payer().identification(), cmd.payer().name(), cmd.payer().phone(),
                cmd.payer().address(), cmd.payer().email()));
        String identification = valid.identification();
        Payer payer = new Payer(identification, valid.name(), valid.phone(), valid.address(), valid.email());

        PaymentPurposeHandler handler = handlerFor(cmd.purpose());
        // the canonical form first of all: the cap's key, what is quoted and what is stored are the same string, so two spellings of the
        // same object (an upper-case UUID or one with short groups) count against the same quota; a malformed one fails here, without
        // spending quota
        String ref = handler.canonicalRef(cmd.ref());
        // an order for this same reference already claimed or settling: that one is resumed (the page queries its status) instead of
        // opening a second charge. Before the caps: retrying from a reloaded tab spends no quota and leaves no row
        UUID inProgress = intents.inProgress(cmd.tenantId(), cmd.purpose(), ref).orElse(null);
        if (inProgress != null) {
            log.info("Pedido PagoPlux {} en curso para la misma referencia: institución {}, propósito {}", inProgress, cmd.tenantId(), cmd.purpose());
            throw new DomainException(ErrorCode.PAYMENT_IN_PROGRESS).withProperty("intentId", inProgress.toString());
        }
        // before quoting: a throttled order neither calls the consumer nor leaves a row
        throttle(cmd.tenantId(), cmd.purpose(), ref);
        Quote quote = handler.quote(new QuoteRequest(cmd.tenantId(), cmd.userId(), cmd.purpose(), ref));
        if (quote.amountCents() <= 0) {
            throw new IllegalStateException("El propósito " + cmd.purpose() + " cotizó un importe no positivo: " + quote.amountCents());
        }
        String description = DescriptionSanitizer.clean(quote.description());
        if (description.isEmpty()) description = FALLBACK_DESCRIPTION;
        AmountSplitter.Split split = AmountSplitter.split(quote.amountCents(), cfg.taxMode());

        UUID id = UUID.randomUUID();
        intents.insert(new Intent(id, cmd.tenantId(), cmd.userId(), cmd.purpose(), ref, quote.amountCents(), split.base0Cents(), split.base12Cents(),
                description, hasher.hash(identification), "PENDING", null, null, Instant.now().plus(props.intentTtl()), null, null, null, null, null));
        log.info("Pedido PagoPlux {} creado: institución {}, propósito {}, {} centavos", id, cmd.tenantId(), cmd.purpose(), quote.amountCents());
        return new IntentCreated(id, PayboxDataBuilder.data(cfg, payer, identification, split, description), PayboxDataBuilder.scripts(cfg),
                PayboxDataBuilder.environment(cfg));
    }

    /**
     * Function: status
     *
     * The order's status, only within its institution: another's looks the same as a nonexistent one (404).
     *
     * Parameters:
     *
     *    tenantId - Requester's institution.
     *    intentId - Order queried.
     *
     * Returns:
     *
     *    The order's view.
     *
     * Throws:
     *
     *    DomainException - 404 if it does not exist or belongs to another institution.
     */
    public IntentView status(UUID tenantId, UUID intentId) {
        return intents.byId(intentId).filter(i -> i.tenantId().equals(tenantId)).map(i -> new IntentView(i.id(), i.status(), i.purpose(), i.note()))
                .orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /**
     * Function: throttle
     *
     * Cap per institution's {@code (purpose, reference)} (5 per hour) and, afterwards, per institution per hour, counting database rows
     * (holds across replicas), like the PayPal checkout one: 10 orders of {@code PLAN}/{@code PACK} (together) and 200 of
     * {@code MEMBERSHIP} (public sign-ups arrive in legitimate bursts), 429 when exceeded. It is a brake and not an exact counter: with
     * simultaneous requests a few may slip through.
     */
    private void throttle(UUID tenantId, String purpose, String ref) {
        // the reference's first: with a single valid reference (e.g. the id of a PENDING sign-up) an anonymous user cannot exhaust the
        // whole institution's membership quota (other people's sign-ups and renewals would keep going through)
        int perRef = props.intentsPerHourPerRef();
        List<Instant> sameRef = intents.createdLastHourForRef(tenantId, purpose, ref, perRef);
        if (sameRef.size() >= perRef) throw rateLimited(sameRef, tenantId, purpose, "por referencia");
        boolean membership = "MEMBERSHIP".equals(purpose);
        int limit = membership ? props.intentsPerHourMembership() : props.intentsPerHourCheckout();
        List<Instant> recent = intents.createdLastHour(tenantId, membership ? List.of("MEMBERSHIP") : List.of("PLAN", "PACK"), limit);
        if (recent.size() >= limit) throw rateLimited(recent, tenantId, purpose, "por institución");
    }

    /**
     * Function: rateLimited
     *
     * 429 with the {@code Retry-After}: the quota comes back when the oldest order in the window reaches its hour.
     */
    private static DomainException rateLimited(List<Instant> window, UUID tenantId, String purpose, String which) {
        long retry = Math.max(1, Duration.between(Instant.now(), window.get(0).plus(Duration.ofHours(1))).toSeconds());
        log.warn("Tope de pedidos PagoPlux por hora alcanzado ({}): institución {}, propósito {}", which, tenantId, purpose);
        return new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", retry);
    }

    /**
     * Function: handlerFor
     *
     * The first in Spring's order whose {@code supports} is true.
     */
    private PaymentPurposeHandler handlerFor(String purpose) {
        return handlers.orderedStream().filter(h -> h.supports(purpose)).findFirst().orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, "purpose"));
    }
}
