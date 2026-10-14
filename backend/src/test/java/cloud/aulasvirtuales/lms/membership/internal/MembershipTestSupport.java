package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import cloud.aulasvirtuales.lms.membership.internal.MemberSubscriptionStore.MemberSub;
import cloud.aulasvirtuales.lms.support.RecordingEmailSender;
import cloud.aulasvirtuales.lms.support.TenantApi;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Base de las pruebas de membresías: hereda de {@link BillingTestSupport} (mismo contexto de Spring, institución {@code t} con su admin,
 * PayPal apuntando a FakePayPal, limpieza en cascada). Sin anotaciones propias a propósito: otra configuración crearía otro contexto.
 */
public abstract class MembershipTestSupport extends BillingTestSupport {

    @Autowired protected MemberSubscriptionStore memberSubs;
    @Autowired protected MembershipOfferStore offers;
    @Autowired protected RecordingEmailSender mails;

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
}
