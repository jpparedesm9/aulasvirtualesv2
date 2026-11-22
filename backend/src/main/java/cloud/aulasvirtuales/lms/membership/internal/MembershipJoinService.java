package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.auth.AccountConfirmations;
import cloud.aulasvirtuales.lms.billing.PayPalGateway;
import cloud.aulasvirtuales.lms.billing.PayPalStatus;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.catalog.Courses;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.PreparedPassword;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.identity.UsernameSuggester;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: MembershipJoinService
 *
 * Member sign-up (spec B §4.2): public (creates the PENDING account) or with a session. Only with the sale open (offer activated and
 * Community plan in force); limits counted in the DB: 200 sign-ups per institution per hour and, on the public sign-up, 10 per IP (salted
 * fingerprint) per hour so that a single IP does not exhaust the institution's quota (F1); in addition to the filter's per-minute limit.
 * With price > 0 the PayPal plan is obtained BEFORE creating anything (if PayPal fails no account is left); with price 0 the confirmation
 * link is sent (24 h).
 *
 * With PagoPlux (spec 2026-11-18 §4.6 MEMBERSHIP and §7) the paid sign-up creates the PENDING {@code PAGOPLUX} row without any remote call
 * and returns the path relative to {@code /pagar} ({@link #payUrl}); the webhook activates it when it settles the charge. The sweep closes
 * that PENDING after 48 h ({@code PAGOPLUX_PENDING_MAX_AGE}) and the sign-up never closes it earlier: it only resumes it within
 * {@link #PAGOPLUX_RESUME_MAX_AGE}.
 */
@Service
public class MembershipJoinService {

    static final int JOINS_PER_TENANT_PER_HOUR = 200;
    static final int JOINS_PER_IP_PER_HOUR = 10;
    static final Duration CONFIRM_TTL = Duration.ofHours(24);
    /**
     * Constant: RESUME_MAX_AGE
     *
     * An older PENDING is not resumed (F3): the sweep closes it at 24 h and deletes its account, so a link delivered now could charge
     * someone without an account. It is closed through the same path as the sweep and a new sign-up begins.
     */
    static final Duration RESUME_MAX_AGE = Duration.ofHours(20);
    /**
     * Constant: PAGOPLUX_RESUME_MAX_AGE
     *
     * Window in which a PagoPlux PENDING is resumed (same account and password): within the 24 h during which the anonymous quote accepts
     * the row ({@link MemberSubscriptionService#PENDING_MAX_AGE}), with an hour of margin to pay. Once past, the sign-up answers 409
     * MEMBERSHIP_EXISTS and does NOT close it: a charge already started in the Paybox can still settle it and only the sweep retires it at
     * 48 h.
     */
    static final Duration PAGOPLUX_RESUME_MAX_AGE = Duration.ofHours(23);
    /**
     * Constant: PUBLIC_RETURN_PATH
     *
     * Return of the public sign-up after {@code /pagar} (the return page queries the status with {@code sub}).
     */
    static final String PUBLIC_RETURN_PATH = "/unirse/retorno?sub=";
    /**
     * Constant: PAYPAL_SWITCH_MIN_AGE
     *
     * Minimum age of a PayPal PENDING to switch it to PagoPlux (Ruling 14): younger, PayPal's approval tab may still be open and approve it
     * after it is closed here (first-cycle charge on a closed row and a deleted account); the «sign-up in progress» conflict of each path
     * is answered.
     */
    static final Duration PAYPAL_SWITCH_MIN_AGE = Duration.ofMinutes(15);
    static final int MAX_PUBLIC_COURSES = 50;

    public record PublicCourse(UUID id, String fullName, String summary) { }
    /**
     * Class: PublicView
     *
     * {@code pagoPluxEnabled}: PagoPlux active on the platform ({@link PagoPluxStatus#enabled()}); {@code paypalConfigured}: PayPal
     * configured ({@code PayPalGateway.configured()}, the same value as the offer). With both, the sign-up page offers only the methods
     * that exist. {@code pagoPluxTaxIncluded}: the price charged with PagoPlux includes VAT ({@link PagoPluxStatus#taxIncluded()}); the
     * payment page announces it.
     */
    public record PublicView(boolean enabled, int priceCents, String title, String benefits, List<PublicCourse> courses, boolean pagoPluxEnabled,
                             boolean paypalConfigured, boolean pagoPluxTaxIncluded) { }
    /**
     * Class: JoinResult
     *
     * {@code approvalUrl}: PayPal link; {@code payUrl}: path relative to PagoPlux's {@code /pagar}; both null on a free sign-up.
     */
    public record JoinResult(UUID subscriptionId, String approvalUrl, boolean confirmationSent, String payUrl) {
        static JoinResult paypal(UUID id, String approvalUrl) { return new JoinResult(id, approvalUrl, false, null); }
        static JoinResult free(UUID id, boolean confirmationSent) { return new JoinResult(id, null, confirmationSent, null); }
        static JoinResult pagoPlux(UUID id, String back) { return new JoinResult(id, null, false, MembershipJoinService.payUrl(id, back)); }
    }
    /**
     * Class: Mine
     *
     * «My membership»: the subscription that counts, its approved successor (null if they did not keep the cancelled one) and whether they
     * can keep it now. {@code keepPriceCents} is today's offer price at which it would be kept; null if they cannot.
     */
    public record Mine(MemberSub current, MemberSub successor, boolean keepAvailable, Integer keepPriceCents) { }

    private final MembershipOfferService offers;
    private final MembershipOfferStore offerStore;
    private final MemberSubscriptionStore subs;
    private final MemberSubscriptionService lifecycle;
    private final UserAccounts accounts;
    private final AccountConfirmations confirmations;
    private final PayPalGateway paypal;
    private final Courses courses;
    private final TenantLookup tenants;
    private final TransactionTemplate tx;
    private final PagoPluxStatus pagoPlux;

    MembershipJoinService(MembershipOfferService offers, MembershipOfferStore offerStore, MemberSubscriptionStore subs, MemberSubscriptionService lifecycle,
                          UserAccounts accounts, AccountConfirmations confirmations, PayPalGateway paypal, Courses courses, TenantLookup tenants,
                          PlatformTransactionManager txManager, PagoPluxStatus pagoPlux) {
        this.pagoPlux = pagoPlux;
        this.offers = offers; this.offerStore = offerStore; this.subs = subs; this.lifecycle = lifecycle; this.accounts = accounts;
        this.confirmations = confirmations; this.paypal = paypal; this.courses = courses; this.tenants = tenants;
        this.tx = new TransactionTemplate(txManager);
    }

    /**
     * Function: pagoPluxFor
     *
     * Is it charged with PagoPlux? An explicit method ({@code PAYPAL}/{@code PAGOPLUX}) is always respected. Without one: PayPal if it is
     * configured; otherwise, PagoPlux if it is active (platform with PagoPlux only, Ruling 13); otherwise, PayPal (and its usual error if
     * needed).
     */
    public boolean pagoPluxFor(String provider) {
        if (provider != null) return "PAGOPLUX".equals(provider);
        return !paypal.configured() && pagoPlux.enabled();
    }

    /**
     * Function: publicView
     *
     * What the visitor sees: with the sale closed only {@code enabled=false} (no courses). The context's institution. The courses of a
     * closed period are not advertised: the membership sync does not enroll a new member in them.
     */
    public PublicView publicView(UUID tenantId, boolean withCourses) {
        MembershipOfferStore.Offer o = offerStore.get(tenantId);
        boolean open = offers.open(tenantId);
        List<PublicCourse> list = open && withCourses
                ? courses.visibleCourses().stream().filter(c -> !c.readOnly()).limit(MAX_PUBLIC_COURSES)
                        .map(c -> new PublicCourse(c.id(), c.fullName(), c.summary())).toList()
                : List.of();
        return new PublicView(open, o.priceCents(), o.title(), o.benefits(), list, pagoPlux.enabled(), paypal.configured(), pagoPlux.taxIncluded());
    }

    /**
     * Function: joinNew
     *
     * Public sign-up: creates the PENDING account and its PENDING subscription in one transaction (under the institution's sign-up lock,
     * which recounts the hourly cap); with price 0 it sends the confirmation link after the commit, with price > 0 it then creates, outside
     * any transaction, the PayPal subscription. An institution without seats answers like a closed sale (its figures are not revealed).
     */
    public JoinResult joinNew(UUID tenantId, String displayName, String email, String password, String locale, String clientIp) {
        return joinNew(tenantId, displayName, email, password, locale, clientIp, false);
    }

    /**
     * Function: joinNewPrepaid
     *
     * Public sign-up paid with PagoPlux: like {@link #joinNew(UUID, String, String, String, String, String)} (same lock, caps per IP and
     * institution and password prepared outside the transaction) but the row is PENDING {@code PAGOPLUX}, without a plan or a PayPal
     * subscription or email, and the response carries {@code payUrl} with a return to {@value #PUBLIC_RETURN_PATH} followed by the id. 503
     * PAGOPLUX_NOT_CONFIGURED without PagoPlux. With the free offer, the usual free sign-up (the payment method does not matter).
     */
    public JoinResult joinNewPrepaid(UUID tenantId, String displayName, String email, String password, String locale, String clientIp) {
        return joinNew(tenantId, displayName, email, password, locale, clientIp, true);
    }

    private JoinResult joinNew(UUID tenantId, String displayName, String email, String password, String locale, String clientIp, boolean pagoPluxAsked) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        boolean free = offer.priceCents() == 0;
        boolean prepaid = pagoPluxAsked && !free;
        if (prepaid) requirePagoPlux();
        String mail = email.trim();
        String ipHash = ipHash(tenantId, clientIp);
        Optional<UserAccount> existing = TenantContext.runAs(tenantId, () -> accounts.findByLogin(mail));
        if (existing.isPresent()) {
            Optional<JoinResult> resumed = resume(tenantId, existing.get(), password, prepaid);
            if (resumed.isPresent()) return resumed.get();
            // old PENDING closed (F3): new sign-up only if its account was deleted (if PayPal had approved it, they are already a member)
            if (TenantContext.runAs(tenantId, () -> accounts.findByLogin(mail)).isPresent()) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        }
        throttle(tenantId, ipHash);   // before PayPal: the atomic count is repeated inside the sign-up transaction
        MembershipOfferService.PayPalPlan plan = free || prepaid ? null : offers.ensurePayPalPlan(tenantId);
        int price = free ? 0 : prepaid ? offer.priceCents() : plan.priceCents();
        MemberSource source = free ? MemberSource.FREE : prepaid ? MemberSource.PAGOPLUX : MemberSource.PAYPAL;
        // The hash (Argon2, expensive on purpose) before opening the sign-up transaction: it does not hold a pool connection while it is
        // computed.
        PreparedPassword prepared = TenantContext.runAs(tenantId, () -> accounts.preparePassword(password));
        NewUser newUser = new NewUser(UsernameSuggester.fromEmail(mail), mail, displayName.trim(), null, locale == null ? "es" : locale);
        MemberSub pending;
        try {
            pending = TenantContext.runAs(tenantId, () -> tx.execute(st -> {
                UserAccount u = accounts.createPending(newUser, prepared);   // the seat, outside the sign-up lock
                subs.lockJoins(tenantId);
                throttle(tenantId, ipHash);
                MemberSub s = MemberSub.pending(tenantId, u.id(), price, source);
                subs.insert(s, true, ipHash);   // this sign-up created the account: closing it may delete it (F4)
                if (free) confirmations.sendConfirmation(u.id(), CONFIRM_TTL);
                return s;
            }));
        } catch (DomainException e) {
            if (e.code() == ErrorCode.CONFLICT) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);   // race with another sign-up with the same email
            if (e.code() == ErrorCode.PLAN_LIMIT_REACHED) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);   // no seats: no figures to the visitor
            throw e;
        }
        if (free) return JoinResult.free(pending.id(), true);
        if (prepaid) return JoinResult.pagoPlux(pending.id(), PUBLIC_RETURN_PATH + pending.id());   // the payment activates it: nothing else to create
        PayPalGateway.RemoteSubscription created = lifecycle.attachPayPal(pending, plan.id(), hostname(tenantId));
        return JoinResult.paypal(pending.id(), created.approveUrl());
    }

    /**
     * Function: resume
     *
     * Email already registered (R8): only a PENDING account with its PENDING sign-up open and the SAME password resumes the sign-up (same
     * PayPal link or resend of the email); everything else is 409 MEMBERSHIP_EXISTS. A PENDING older than {@link #RESUME_MAX_AGE} is closed
     * with {@code abandonPending} (the sweep's path: PayPal read outside any transaction, closure under the row lock and deletion of the
     * account only if the sign-up created it) and returns empty so the caller starts a new sign-up (F3).
     *
     * A PagoPlux PENDING is never closed here (Ruling 3): a charge started in the Paybox may be on its way and only the sweep retires it,
     * at 48 h. It is resumed (same {@code payUrl}) while it is younger than {@link #PAGOPLUX_RESUME_MAX_AGE}, whichever method the sign-up
     * asks for; older, 409 MEMBERSHIP_EXISTS. Conversely, whoever started with PayPal and comes back choosing PagoPlux ({@code prepaid})
     * has the PayPal PENDING retired through the same sweep path (if PayPal already approved it, it is reconciled and the account stays:
     * 409) and starts again, but only if that PENDING is at least {@link #PAYPAL_SWITCH_MIN_AGE} old; younger, 409 MEMBERSHIP_EXISTS
     * (Ruling 14).
     */
    private Optional<JoinResult> resume(UUID tenantId, UserAccount u, String password, boolean prepaid) {
        Optional<MemberSub> open = subs.openOf(tenantId, u.id()).filter(s -> s.status() == SubscriptionStatus.PENDING);
        boolean resumable = u.status() == UserAccount.UserStatusView.PENDING && open.isPresent()
                && TenantContext.runAs(tenantId, () -> accounts.verifyPassword(u.id(), password));
        if (!resumable) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        MemberSub s = open.get();
        if (s.source() == MemberSource.PAGOPLUX) {
            if (s.createdAt().isBefore(Instant.now().minus(PAGOPLUX_RESUME_MAX_AGE))) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
            return Optional.of(JoinResult.pagoPlux(s.id(), PUBLIC_RETURN_PATH + s.id()));
        }
        boolean switching = prepaid && s.source() == MemberSource.PAYPAL;
        if (switching && s.createdAt().isAfter(Instant.now().minus(PAYPAL_SWITCH_MIN_AGE))) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        if (s.createdAt().isBefore(Instant.now().minus(RESUME_MAX_AGE)) || switching) {
            lifecycle.abandonPending(s);
            return Optional.empty();
        }
        if (s.source() == MemberSource.FREE) {
            TenantContext.runAs(tenantId, () -> tx.executeWithoutResult(st -> confirmations.sendConfirmation(u.id(), CONFIRM_TTL)));
            return Optional.of(JoinResult.free(s.id(), true));
        }
        String approval = pendingApproval(s);
        if (approval == null) throw new DomainException(ErrorCode.MEMBERSHIP_EXISTS);
        return Optional.of(JoinResult.paypal(s.id(), approval));
    }

    /**
     * Function: joinSignedIn
     *
     * Sign-up of a person with a session (without creating an account). With an unapproved PayPal PENDING it returns its link; with another
     * open one, 409.
     */
    public JoinResult joinSignedIn(UUID tenantId, UUID userId) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        Optional<MemberSub> open = subs.openOf(tenantId, userId);
        if (open.isPresent()) {
            String approval = open.get().status() == SubscriptionStatus.PENDING ? pendingApproval(open.get()) : null;
            if (approval == null) throw new DomainException(ErrorCode.BILLING_STATE);
            return JoinResult.paypal(open.get().id(), approval);
        }
        throttle(tenantId);
        if (offer.priceCents() == 0) return JoinResult.free(lifecycle.grantFree(tenantId, userId).id(), false);
        MembershipOfferService.PayPalPlan plan = offers.ensurePayPalPlan(tenantId);
        MemberSub pending = MemberSub.pending(tenantId, userId, plan.priceCents(), MemberSource.PAYPAL);
        try {
            tx.executeWithoutResult(st -> {
                subs.lockJoins(tenantId);
                throttle(tenantId);
                subs.insert(pending);
            });
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BILLING_STATE);   // another tab created it at the same time
        }
        PayPalGateway.RemoteSubscription created = lifecycle.attachPayPal(pending, plan.id(), hostname(tenantId));
        return JoinResult.paypal(pending.id(), created.approveUrl());
    }

    /**
     * Function: joinSignedInPrepaid
     *
     * Sign-up with a session paid with PagoPlux: the user's {@code PAGOPLUX} PENDING (their own if they already have one; if they had an
     * unapproved PayPal PENDING at least {@link #PAYPAL_SWITCH_MIN_AGE} old, it is retired like an abandoned checkout; younger, 409
     * BILLING_STATE) with {@code payUrl} returning to {@value MemberSubscriptionService#KEEP_RETURN_PATH}. Another open one, 409
     * BILLING_STATE (like the PayPal sign-up). Free offer: the usual free sign-up. 503 without PagoPlux.
     */
    public JoinResult joinSignedInPrepaid(UUID tenantId, UUID userId) {
        MembershipOfferStore.Offer offer = offers.requireOpen(tenantId);
        if (offer.priceCents() == 0) return joinSignedIn(tenantId, userId);
        requirePagoPlux();
        Optional<MemberSub> open = subs.openOf(tenantId, userId);
        if (open.isPresent() && open.get().status() == SubscriptionStatus.PENDING && open.get().succeedsId() == null) {
            MemberSub s = open.get();
            if (s.source() == MemberSource.PAGOPLUX) return JoinResult.pagoPlux(s.id(), MemberSubscriptionService.KEEP_RETURN_PATH);
            boolean young = s.createdAt().isAfter(Instant.now().minus(PAYPAL_SWITCH_MIN_AGE));
            if (s.source() == MemberSource.PAYPAL && young) throw new DomainException(ErrorCode.BILLING_STATE);   // Ruling 14: PayPal sign-up in progress
            if (s.source() == MemberSource.PAYPAL && !lifecycle.abandonPending(s).status().open()) open = subs.openOf(tenantId, userId);
        }
        if (open.isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);
        throttle(tenantId);
        MemberSub pending = MemberSub.pending(tenantId, userId, offer.priceCents(), MemberSource.PAGOPLUX);
        try {
            tx.executeWithoutResult(st -> {
                subs.lockJoins(tenantId);
                throttle(tenantId);
                subs.insert(pending);   // the account already existed: closing this PENDING never deletes it
            });
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BILLING_STATE);   // another tab created it at the same time
        }
        return JoinResult.pagoPlux(pending.id(), MemberSubscriptionService.KEEP_RETURN_PATH);
    }

    /**
     * Function: renew
     *
     * «Renew» in «My membership» (PagoPlux prepaid): requires PagoPlux (503) and the sale open and paid (409 MEMBERSHIP_CLOSED); the row is
     * chosen by {@link MemberSubscriptionService#renewPrepaid}. The {@code payUrl} returns to «My membership».
     */
    public JoinResult renew(UUID tenantId, UUID userId) {
        requirePagoPlux();
        if (offers.requireOpen(tenantId).priceCents() <= 0) throw new DomainException(ErrorCode.MEMBERSHIP_CLOSED);
        return JoinResult.pagoPlux(lifecycle.renewPrepaid(tenantId, userId), MemberSubscriptionService.KEEP_RETURN_PATH);
    }

    /**
     * Function: afterReturn
     *
     * Return after paying: the status of THIS institution's subscription (404 if it belongs to another). A PayPal one is reconciled first
     * (idempotent); a PagoPlux one is returned as is, without a remote call: the webhook activates it and the return page queries again.
     */
    public SubscriptionStatus afterReturn(UUID tenantId, UUID subscriptionId) { return afterReturnRow(tenantId, subscriptionId).status(); }

    /**
     * Function: afterReturnRow
     *
     * Like {@link #afterReturn}, the whole row (the public return also exposes its source). Same 404 for a nonexistent one or one from
     * another institution.
     */
    public MemberSub afterReturnRow(UUID tenantId, UUID subscriptionId) {
        MemberSub s = subs.byId(subscriptionId).filter(x -> x.tenantId().equals(tenantId)).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        if (s.source() == MemberSource.PAGOPLUX) return s;
        return lifecycle.reconcile(s);
    }

    /**
     * Function: confirm
     *
     * Email confirmation of a free sign-up. The link is only valid for a PENDING account (checked by {@code consumeConfirmation}) with an
     * open PENDING FREE subscription (checked by {@code confirmFree}); any other case is 401 and rolls back the consumption.
     */
    public MemberSub confirm(UUID tenantId, String token) {
        return lifecycle.confirmFree(tenantId, () -> confirmations.consumeConfirmation(token));
    }

    /**
     * Function: mine
     *
     * «My membership»: the subscription that counts today (the oldest open one that has not ended; otherwise, the oldest open one; with no
     * open ones, the most recent, expired or not), its approved successor if they kept the cancelled one, and whether they can keep it now
     * (with the price of today's offer, null if they cannot).
     */
    public Optional<Mine> mine(UUID tenantId, UUID userId) {
        List<MemberSub> open = subs.openAllOf(tenantId, userId);
        Instant now = Instant.now();
        Optional<MemberSub> current = open.stream().filter(s -> !ended(s, now)).findFirst().or(() -> open.stream().findFirst())
                .or(() -> subs.latestOf(tenantId, userId));
        if (current.isEmpty()) return Optional.empty();
        MembershipOfferStore.Offer offer = offerStore.get(tenantId);
        boolean keep = keepOffered(tenantId, offer) && MemberSubscriptionService.keepable(open, now).isPresent();
        MemberSub successor = lifecycle.approvedSuccessorOf(current.get()).orElse(null);
        // prepaid with what was paid already ended: access ended (inForce) even though the sweep has not yet expired it; it is shown as
        // expired for «Renew»
        MemberSub shown = lapsedPrepaid(current.get(), now)
                ? current.get().with(SubscriptionStatus.EXPIRED, current.get().currentPeriodStart(), current.get().currentPeriodEnd(), current.get().cancelAtPeriodEnd())
                : current.get();
        return Optional.of(new Mine(shown, successor, keep, keep ? offer.priceCents() : null));
    }

    /**
     * Function: keep
     *
     * «Keep my subscription» (spec §4.3): creates the successor of the current cancelled one (PENDING, {@code succeeds_id}, today's offer
     * price, without creating an account or consuming quota) and its PayPal subscription with the first charge on the day what was already
     * paid ends; returns the approval link. An earlier PENDING successor is retired first (like an abandoned checkout). 409 BILLING_STATE
     * if there is no cancelled one with a period ahead, there is already one that renews, or the offer is closed or free.
     *
     * A single successor: it is inserted under the cancelled one's lock, which is checked again there together with it not already having
     * another open one (the unique index admits several marked ones, it does not guarantee it). PayPal, outside any transaction and
     * afterwards.
     */
    public String keep(UUID tenantId, UUID userId) {
        if (!keepOffered(tenantId, offerStore.get(tenantId))) throw new DomainException(ErrorCode.BILLING_STATE);
        if (MemberSubscriptionService.keepable(subs.openAllOf(tenantId, userId), Instant.now()).isEmpty()) throw new DomainException(ErrorCode.BILLING_STATE);
        for (MemberSub o : subs.openAllOf(tenantId, userId)) {
            if (o.succeedsId() != null && o.status() == SubscriptionStatus.PENDING) lifecycle.abandonPending(o);
        }
        MemberSub candidate = MemberSubscriptionService.keepable(subs.openAllOf(tenantId, userId), Instant.now())
                .orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));   // the retired one was already approved: it already renews
        throttle(tenantId);
        MembershipOfferService.PayPalPlan plan = offers.ensurePayPalPlan(tenantId);
        MemberSub successor = MemberSub.pending(tenantId, userId, plan.priceCents(), MemberSource.PAYPAL).succeeding(candidate.id());
        MemberSub cancelled;
        try {
            cancelled = TenantContext.runAs(tenantId, () -> tx.execute(st -> {
                subs.lockJoins(tenantId);   // before the row lock (never the other way around)
                throttle(tenantId);
                subs.lock(candidate.id());
                MemberSub fresh = MemberSubscriptionService.keepable(subs.openAllOf(tenantId, userId), Instant.now())
                        .filter(c -> c.id().equals(candidate.id())).orElseThrow(() -> new DomainException(ErrorCode.BILLING_STATE));
                if (subs.successorOf(fresh.id()).isPresent()) throw new DomainException(ErrorCode.BILLING_STATE);   // another tab created it
                subs.insert(successor, false);   // the account already existed: closing the successor never deletes it
                return fresh;
            }));
        } catch (DataIntegrityViolationException e) {
            throw new DomainException(ErrorCode.BILLING_STATE);
        }
        return lifecycle.attachSuccessor(successor, plan.id(), cancelled.currentPeriodEnd(), hostname(tenantId)).approveUrl();
    }

    /** Does the institution offer something to keep today? Sale open and paid. */
    private boolean keepOffered(UUID tenantId, MembershipOfferStore.Offer offer) { return offer.priceCents() > 0 && offers.open(tenantId); }

    /** Has it already ended? (with the cancellation requested and the period past: the sweep has not yet expired it). */
    private static boolean ended(MemberSub s, Instant now) {
        return (MemberSubscriptionService.cancelRequested(s) || lapsedPrepaid(s, now)) && s.currentPeriodEnd() != null && !s.currentPeriodEnd().isAfter(now);
    }

    /** ACTIVE PagoPlux prepaid whose paid period has already ended? (no grace: what was paid ends there; the sweep will expire it). */
    private static boolean lapsedPrepaid(MemberSub s, Instant now) {
        return s.source() == MemberSource.PAGOPLUX && s.status() == SubscriptionStatus.ACTIVE && s.currentPeriodEnd() != null
                && !s.currentPeriodEnd().isAfter(now);
    }

    /** 503 PAGOPLUX_NOT_CONFIGURED if PagoPlux is not active on the platform. */
    private void requirePagoPlux() {
        if (!pagoPlux.enabled()) throw new DomainException(ErrorCode.PAGOPLUX_NOT_CONFIGURED);
    }

    /**
     * Function: payUrl
     *
     * Relative PagoPlux payment path: {@code /pagar?purpose=MEMBERSHIP&ref=} plus the subscription id and {@code &return=} plus the encoded
     * return path. Relative on purpose: the frontend only accepts allowed internal paths in {@code return}.
     */
    static String payUrl(UUID subscriptionId, String back) {
        return "/pagar?purpose=MEMBERSHIP&ref=" + subscriptionId + "&return=" + URLEncoder.encode(back, StandardCharsets.UTF_8);
    }

    /** Approval link of a PayPal PENDING that is still unapproved, or {@code null}. */
    private String pendingApproval(MemberSub s) {
        if (s.source() != MemberSource.PAYPAL || s.paypalSubscriptionId() == null) return null;
        PayPalGateway.RemoteSubscription r = paypal.getSubscription(s.paypalSubscriptionId());
        return PayPalStatus.of(r.status()) == PayPalStatus.APPROVAL_PENDING ? r.approveUrl() : null;
    }

    /** Cap per institution (all sign-ups, signed-in ones included). */
    private void throttle(UUID tenantId) {
        if (subs.createdLastHour(tenantId) >= JOINS_PER_TENANT_PER_HOUR) throw rateLimited();
    }

    /** Public sign-up: cap per IP (by its fingerprint) and then the institution's. */
    private void throttle(UUID tenantId, String ipHash) {
        if (subs.createdLastHourFromIp(tenantId, ipHash) >= JOINS_PER_IP_PER_HOUR) throw rateLimited();
        throttle(tenantId);
    }

    private static DomainException rateLimited() {
        return new DomainException(ErrorCode.RATE_LIMITED).withProperty("retryAfterSeconds", 3600);
    }

    /**
     * Function: ipHash
     *
     * Salted fingerprint of the client's IP: SHA-256 (hex) of {@code tenantId + ':' + ip}. The plain IP is never stored.
     */
    static String ipHash(UUID tenantId, String clientIp) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest((tenantId + ":" + (clientIp == null ? "" : clientIp)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private String hostname(UUID tenantId) { return tenants.byId(tenantId).orElseThrow().primaryHostname(); }
}
