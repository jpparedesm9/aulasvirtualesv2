package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.FakePayPal;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * Base de las pruebas de membresías: hereda de {@link BillingTestSupport} (mismo contexto de Spring, institución {@code t} con su admin,
 * PayPal apuntando a FakePayPal, limpieza en cascada). Sin anotaciones propias a propósito: otra configuración crearía otro contexto.
 */
public abstract class MembershipTestSupport extends BillingTestSupport {

    @Autowired protected MemberSubscriptionStore memberSubs;
    @Autowired protected MembershipOfferStore offers;
    @Autowired protected RecordingEmailSender mails;
    @Autowired protected UserAccounts userAccounts;
    @Autowired protected MembershipOfferService offerService;
    @Autowired protected MemberSubscriptionService lifecycle;

    @BeforeEach
    void setUpMembership() { mails.clear(); }

    /** La institución de la prueba pasa a modo comunidad. */
    protected void community() { grantCommunity(t.tenantId()); }

    /** Fila de suscripción de miembro insertada directamente (sin PayPal ni eventos). */
    protected UUID memberRow(UUID userId, SubscriptionStatus status, MemberSource source, int priceCents) {
        Instant now = Instant.now();
        MemberSub s = new MemberSub(UUID.randomUUID(), t.tenantId(), userId, priceCents, status, source, null, null,
                status == SubscriptionStatus.PENDING ? null : now, status == SubscriptionStatus.PENDING || source == MemberSource.FREE ? null : now.plusSeconds(30L * 86_400),
                false, null, now, now);
        memberSubs.insert(s);
        return s.id();
    }

    /** Cobro de membresía en billing_payment (los asientos del libro mayor lo referencian). */
    protected UUID payment(UUID memberSubscriptionId, int amountCents) {
        UUID id = UUID.randomUUID();
        superuser("INSERT INTO billing_payment (id, tenant_id, member_subscription_id, kind, amount_cents, paypal_sale_id, status, paid_at) VALUES ('%s', '%s', '%s', 'MEMBERSHIP', %d, 'SALE-T-%s', 'COMPLETED', now())"
                .formatted(id, t.tenantId(), memberSubscriptionId, amountCents, id));
        return id;
    }

    /** Avisos de la institución de prueba de un tipo (la tabla tiene RLS: se cuentan con el superusuario). */
    protected long notices(String type) {
        return superuserCount("SELECT count(*) FROM notification WHERE tenant_id = '" + t.tenantId() + "' AND type = '" + type + "'");
    }

    /** Curso de la institución de prueba (lo crea el admin por la API); devuelve su id. */
    protected String course(String shortName, boolean visible) {
        return TenantApi.json(api.post(admin, "/api/tenant/courses",
                "{\"shortName\":\"%s\",\"fullName\":\"Curso %s\",\"visible\":%s}".formatted(shortName, shortName, visible)), "$.id");
    }

    /** Webhook firmado (FakePayPal acepta la firma "ok") con un id de evento único: paypal_event es global. */
    protected MvcTestResult webhook(String type, String resourceJson) { return webhook("WH-M-" + UUID.randomUUID(), type, resourceJson); }

    protected MvcTestResult webhook(String eventId, String type, String resourceJson) {
        return mvc.post().uri("/api/webhooks/paypal").contentType(MediaType.APPLICATION_JSON).content(FakePayPal.get().webhookEvent(eventId, type, resourceJson))
                .header("PAYPAL-TRANSMISSION-ID", "tx-" + UUID.randomUUID()).header("PAYPAL-TRANSMISSION-TIME", "2026-10-14T10:00:00Z")
                .header("PAYPAL-TRANSMISSION-SIG", "ok").header("PAYPAL-CERT-URL", "https://api.sandbox.paypal.com/cert").header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .exchange();
    }

    /** Socio PENDING con su suscripción de PayPal creada (APPROVAL_PENDING), como la deja el alta pública. La oferta debe estar abierta con precio > 0. */
    protected MemberSub pendingPaid(String username) {
        UserAccount u = TenantContext.runAs(t.tenantId(), () -> userAccounts.createPending(new NewUser(username, username + "@x.test", "Socio " + username, "ClaveSocio123", "es")));
        MembershipOfferService.PayPalPlan plan = offerService.ensurePayPalPlan(t.tenantId());
        MemberSub pending = MemberSub.pending(t.tenantId(), u.id(), plan.priceCents(), MemberSource.PAYPAL);
        memberSubs.insert(pending, true);   // como el alta pública: la cuenta la creó el alta
        lifecycle.attachPayPal(pending, plan.id(), t.host());
        return memberSubs.byId(pending.id()).orElseThrow();
    }

    /** Socio con la suscripción aprobada en PayPal y conciliada (ACTIVE). */
    protected MemberSub activeMember(String username) {
        MemberSub s = pendingPaid(username);
        FakePayPal.get().activate(s.paypalSubscriptionId());
        return lifecycle.reconcile(s);
    }
}
