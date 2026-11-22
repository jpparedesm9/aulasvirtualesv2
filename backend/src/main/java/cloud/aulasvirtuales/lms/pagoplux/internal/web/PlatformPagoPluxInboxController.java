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
 * The portal's «PagoPlux» inbox (spec 2026-11-18 §8): unmatched notices (with their candidate orders), orders in {@code REVIEW}, orders
 * stuck in {@code CLAIMED} or {@code SETTLING} and notices with a state other than {@code PAGADO} (plus the quarantine of unreadable
 * notices), with the actions «Link to order» (revalidates the amount and settles), «Discard with note» (a real unmatched notice), «Release
 * transaction» (an order that took another payer's transaction releases it and the notice goes back to the inbox to be linked to the
 * correct order), «Register notice» (a {@code PAGADO} quarantine row becomes, with the id and amount the person reads in the PagoPlux
 * dashboard, an unmatched notice that «Link to order» settles; on its own it grants nothing), «Annul registration» (wave 3: undoes a
 * hand-registered notice that has not been linked yet and reopens its quarantine row, to register it again with the correct data:
 * correcting is annulling and registering again; «Discard with note» does not apply to it), «Discard quarantine row» (wave 3: closes with a
 * note an unresolved row that is not a real charge) and «Send to review» (a stuck {@code CLAIMED} order moves to {@code REVIEW} with a note
 * and stops blocking its reference; from there it can be released). The stuck and other-state lists only have their own actions: a stuck
 * {@code CLAIMED} is sent to review; a quarantine row is discarded with a note and, if it is {@code PAGADO}, it is registered; a stuck
 * {@code SETTLING} and notices stored with another state are read-only. PLATFORM_ADMIN only, with the same conditional wiring as the
 * settings; each action is recorded in {@code platform_audit} with ids and outcome, never the note or amounts or payer data (a 4xx exits
 * before touching anything and is not audited).
 */
@RestController
@RequestMapping("/api/platform/pagoplux/inbox")
@PreAuthorize("hasAuthority('PLATFORM_ADMIN')")
@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
public class PlatformPagoPluxInboxController {

    /** Rows of each inbox list: it is a work queue, not a history. */
    static final int LIMIT = 100;
    static final int NOTE_MAX = 500;
    /**
     * Maximum age, in days, of the STORED NOTICES listed by «Notices with another state» (work queue, not history). It does not apply to
     * quarantine: PagoPlux received a 200 and does not retry, so that row is the only trace of a notice that was not applied and it does
     * not expire with age (it is not cut off at 14 days). Since wave 3 a row can be discarded with a note: then it leaves the list, but
     * only by a decision of a platform person, audited and with the note stored on the row; it is never lost silently.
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
     * «Notices with another state» (wave 1, R2; wave 2, R7): the notices stored with a state other than {@code PAGADO} from the last
     * {@value #OTHER_STATES_DAYS} days (read-only) plus the unresolved quarantine rows of ANY date («Register notice» actions if they are
     * {@code PAGADO} and «Discard row», wave 3: a discarded or registered one leaves the list), together and at most {@value #LIMIT}. First
     * go the quarantine rows with state {@code PAGADO} (money received that was never applied; they are only discarded with an explicit
     * note and must not be lost under a newer burst of junk; one whose registration was annulled comes back here, at the top, with its
     * original reception date), most recent first, and then everything else, most recent first.
     *
     * Each source is requested with its own cap and in an order that is this list's restricted to it (stored notices, from the most recent
     * to the oldest; quarantine, with the {@code PAGADO} ones first and then by date: {@link PagoPluxEventStore#quarantined}). That is why
     * the joint cut never loses a row that should stay ahead of another that is kept: if a source leaves a row out, there are already
     * {@value #LIMIT} rows from that same source ahead of it, and then it would not fit in the joint cut either. In particular, the
     * unresolved {@code PAGADO} ones (up to {@value #LIMIT}, the most recent if there were more) always open the quarantine query's result
     * and therefore the list, and an old quarantine row only gets in if there is room: it never displaces a newer row or a pinned one.
     */
    private List<OtherStateNotice> otherStates(Instant now) {
        Instant since = now.minus(Duration.ofDays(OTHER_STATES_DAYS));
        return Stream.concat(events.otherStates(since, LIMIT).stream().map(OtherStateNotice::of), events.quarantined(LIMIT).stream().map(OtherStateNotice::of))
                .sorted(Comparator.comparing((OtherStateNotice n) -> !pinned(n)).thenComparing(OtherStateNotice::receivedAt, Comparator.reverseOrder())
                        .thenComparing(OtherStateNotice::id))
                .limit(LIMIT).toList();
    }

    /** Is it pinned at the top (R7)? A quarantine row whose state is exactly {@code PAGADO}; one without a state (null) is not. */
    private static boolean pinned(OtherStateNotice n) { return n.kind() == NoticeKind.QUARANTINE && PagoPluxEventStore.PINNED_STATE.equals(n.state()); }

    @PostMapping("/events/{eventId}/link")
    public LinkResult link(@PathVariable UUID eventId, @Valid @RequestBody LinkBody body) {
        UUID actor = actor();
        Settlement s;
        try {
            s = settlement.linkFromInbox(eventId, body.intentId(), actor);
        } catch (RuntimeException e) {
            // a 4xx exits before touching anything (there is no outcome to audit); another failure arrives with the notice already matched
            // and the order in settlement (the retry completes it): a record remains of who linked it
            if (!(e instanceof DomainException d && d.code().status().is4xxClientError())) {
                settings.recordAudit(actor, "pagoplux.inbox.link", null, ids(eventId, body.intentId()) + " status=ERROR");
            }
            throw e;
        }
        settings.recordAudit(actor, "pagoplux.inbox.link", null, ids(eventId, body.intentId()) + " status=" + s.status());
        return new LinkResult(s.intentId(), s.eventId(), s.status());
    }

    /**
     * «Discard with note» a real unmatched notice. 404 if it does not exist; 409 if it is not in the inbox or it is a hand-registered
     * notice that is still open (that one is annulled: {@link #annul}).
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
     * «Register notice» (wave 2): an unresolved {@code PAGADO} quarantine row becomes an open, unmatched notice. 422 with the {@code field}
     * property ({@code transactionId}, {@code amountCents} or {@code note}), never the value; 404 if the row does not exist; 409 if it is
     * already resolved or its state is not {@code PAGADO}. If a notice for that transaction already existed it answers 200 with
     * {@code created=false} and the existing one's id. Audit: ids and outcome.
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
     * «Annul registration» (wave 3, R1, R2 and R8): undoes a notice that «Register notice» created and that is still open and unmatched: it
     * removes it and reopens its quarantine row (which comes back pinned at the top, with its original date) to register it again with the
     * correct data. Without a body and without a response (200). 404 if the notice does not exist (also the second of two simultaneous
     * annulments: it is no longer there); 409 if it cannot be annulled and stays intact: matched with an order, closed, real from the
     * webhook or without an origin row. Audit only if it was annulled: the ids of the notice and the row, never the note or the amount.
     */
    @PostMapping("/events/{eventId}/annul")
    @ResponseStatus(HttpStatus.OK)
    public void annul(@PathVariable UUID eventId) {
        UUID actor = actor();
        Annulment a = settlement.annulRegisteredFromInbox(eventId, actor);
        settings.recordAudit(actor, "pagoplux.inbox.annul", null, "event=" + eventId + " quarantine=" + a.quarantineId());
    }

    /**
     * «Discard quarantine row» (wave 3, R4 and R8): closes with a note an unresolved row (of any state and reason) that does not correspond
     * to a real charge; it never creates a notice or touches orders. 422 with {@code field=note} (same rule as «Discard»; before looking up
     * the row, so also if it does not exist), never the value; 404 if the row does not exist; 409 if it was already resolved (registered,
     * discarded or closed by hand). The note is only stored in the table: neither the API nor the audit (the row's id) expose it.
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
     * «Send to review» (wave 2, R6): a stuck {@code CLAIMED} order moves to {@code REVIEW} with the person's note. 422 with the
     * {@code field=note} property (same rule as «Discard»), never the value; 404 if the order does not exist; 409 if it is not a stuck
     * {@code CLAIMED} (a {@code SETTLING} or a {@code PAID} never go back). Audit: only the order's id, never the note.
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

    /** The institution's slug (null if it no longer exists), one query per institution on each inbox read. */
    private String slug(Map<UUID, Optional<String>> cache, UUID tenantId) {
        return cache.computeIfAbsent(tenantId, id -> tenants.byId(id).map(TenantInfo::slug)).orElse(null);
    }

    private static String ids(UUID eventId, UUID intentId) { return "event=" + eventId + " intent=" + intentId; }

    /** Required note of 1 to {@value #NOTE_MAX} characters, without control or direction characters (like the withdrawal notes). */
    static String clean(String value) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty() || v.length() > NOTE_MAX || hasHiddenCharacters(v, false)) throw invalid("note");
        return v;
    }

    /**
     * The {@code id_transaccion} the person types (R5): like the claim's ({@link TransactionIds#normalize}: without surrounding spaces,
     * from 1 to {@value TransactionIds#MAX} characters) and also without control or Unicode format characters (e.g. a zero-width space),
     * which are not visible and would make the transaction not match the order's or the PagoPlux dashboard's.
     */
    static String transactionId(String value) {
        String v = TransactionIds.normalize(value);
        if (v == null || hasHiddenCharacters(v, true)) throw invalid("transactionId");
        return v;
    }

    /**
     * The typed amount, in cents: an integer from 1 to {@link Integer#MAX_VALUE}. It arrives as a {@link BigDecimal} so as not to truncate
     * a decimal ({@code 12.9}) nor let one outside the {@code int} range ({@code 3000000000}) come out as a 400 from the framework: both
     * are 422 with {@code field=amountCents}. {@code 12.0} is the integer 12 and is accepted.
     */
    static int amountCents(BigDecimal value) {
        if (value == null || value.signum() <= 0 || value.stripTrailingZeros().scale() > 0 || value.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) > 0) {
            throw invalid("amountCents");
        }
        return value.intValueExact();
    }

    /**
     * Does {@code v} carry control characters, line or paragraph separators or direction marks (embedding, override and isolate)? With
     * {@code alsoFormat}, also any other Unicode format character (zero-width space, byte-order mark, soft hyphen...). The note does not
     * ask for it (it still accepts, e.g., the zero-width joiner of composed emoji); an id, which is compared by its exact text, does.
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

    /** Defense in depth: besides PLATFORM_ADMIN, the principal must be a platform person. */
    private static UUID actor() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.PLATFORM || p.userId() == null) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
