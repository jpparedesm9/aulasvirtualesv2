package cloud.aulasvirtuales.lms.membership.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import cloud.aulasvirtuales.lms.membership.MemberSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Suscripciones de miembros ({@code member_subscription}, tabla global). */
@Component
public class MemberSubscriptionStore {

    public record MemberSub(UUID id, UUID tenantId, UUID userId, int priceCents, SubscriptionStatus status, MemberSource source,
                            String paypalSubscriptionId, String paypalPlanId, Instant currentPeriodStart, Instant currentPeriodEnd,
                            boolean cancelAtPeriodEnd, Instant expiringNotifiedAt, Instant createdAt, Instant updatedAt) {
        public static MemberSub pending(UUID tenantId, UUID userId, int priceCents, MemberSource source) {
            Instant now = Instant.now();
            return new MemberSub(UUID.randomUUID(), tenantId, userId, priceCents, SubscriptionStatus.PENDING, source, null, null, null, null, false, null, now, now);
        }
        public MemberSub with(SubscriptionStatus status, Instant start, Instant end, boolean cancel) {
            return new MemberSub(id, tenantId, userId, priceCents, status, source, paypalSubscriptionId, paypalPlanId, start, end, cancel,
                    expiringNotifiedAt, createdAt, Instant.now());
        }
        public MemberSub withExpiringNotified(Instant at) {
            return new MemberSub(id, tenantId, userId, priceCents, status, source, paypalSubscriptionId, paypalPlanId, currentPeriodStart,
                    currentPeriodEnd, cancelAtPeriodEnd, at, createdAt, Instant.now());
        }
    }

    /**
     * Dueño de un cobro de membresía: institución del pago ({@code billing_payment}, de billing; aquí solo se lee) y la suscripción de
     * miembro a la que apunta con su institución (nulas si el pago no apunta a ninguna). El libro mayor exige que coincidan (P5).
     */
    public record PaymentOwner(UUID paymentId, UUID paymentTenantId, UUID memberSubscriptionId, UUID subscriptionTenantId) {
        public boolean consistent(UUID tenantId) { return tenantId.equals(paymentTenantId) && tenantId.equals(subscriptionTenantId); }
    }

    private static final String OWNER = """
            SELECT p.id, p.tenant_id AS payment_tenant, p.member_subscription_id, m.tenant_id AS sub_tenant
              FROM billing_payment p LEFT JOIN member_subscription m ON m.id = p.member_subscription_id""";

    private static final String COLS = """
            id, tenant_id, user_id, price_cents, status, source, paypal_subscription_id, paypal_plan_id, current_period_start, current_period_end,
            cancel_at_period_end, expiring_notified_at, created_at, updated_at""";
    private final JdbcClient jdbc;

    MemberSubscriptionStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static MemberSub map(ResultSet rs, int n) throws SQLException {
        return new MemberSub(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("user_id", UUID.class),
                rs.getInt("price_cents"), SubscriptionStatus.valueOf(rs.getString("status")), MemberSource.valueOf(rs.getString("source")),
                rs.getString("paypal_subscription_id"), rs.getString("paypal_plan_id"), MembershipJdbc.ts(rs, "current_period_start"),
                MembershipJdbc.ts(rs, "current_period_end"), rs.getBoolean("cancel_at_period_end"), MembershipJdbc.ts(rs, "expiring_notified_at"),
                MembershipJdbc.ts(rs, "created_at"), MembershipJdbc.ts(rs, "updated_at"));
    }

    /** {@code DataIntegrityViolationException} si el usuario ya tiene una suscripción abierta en la institución (member_sub_one_open). */
    @Transactional
    public void insert(MemberSub s) { insert(s, false); }

    /**
     * Como {@link #insert(MemberSub)}; {@code createdAccount} indica que el alta creó la cuenta PENDING del usuario: solo entonces el
     * cierre de esta PENDING puede borrar la cuenta (nunca la de alguien que ya existía y un admin puso en PENDING).
     */
    @Transactional
    public void insert(MemberSub s, boolean createdAccount) { insert(s, createdAccount, null); }

    /** Alta pública: además guarda la huella de la IP del cliente ({@code clientIpHash}, nunca la IP) para el tope por IP y hora. */
    @Transactional
    public void insert(MemberSub s, boolean createdAccount, String clientIpHash) {
        jdbc.sql("""
                INSERT INTO member_subscription (id, tenant_id, user_id, price_cents, status, source, paypal_subscription_id, paypal_plan_id,
                    current_period_start, current_period_end, cancel_at_period_end, created_account, client_ip_hash, created_at, updated_at)
                VALUES (:id, :tenant, :user, :price, :status, :source, :pp, :plan, :start, :end, :cancel, :createdAccount, :ipHash, :created, :updated)""")
                .param("createdAccount", createdAccount).param("ipHash", clientIpHash, Types.VARCHAR)
                .param("id", s.id()).param("tenant", s.tenantId()).param("user", s.userId()).param("price", s.priceCents())
                .param("status", s.status().name()).param("source", s.source().name()).param("pp", s.paypalSubscriptionId()).param("plan", s.paypalPlanId())
                .param("start", MembershipJdbc.odt(s.currentPeriodStart())).param("end", MembershipJdbc.odt(s.currentPeriodEnd()))
                .param("cancel", s.cancelAtPeriodEnd()).param("created", MembershipJdbc.odt(s.createdAt())).param("updated", MembershipJdbc.odt(s.updatedAt()))
                .update();
    }

    @Transactional
    public void update(MemberSub s) {
        jdbc.sql("""
                UPDATE member_subscription SET status = :status, current_period_start = :start, current_period_end = :end,
                       cancel_at_period_end = :cancel, expiring_notified_at = :notified, updated_at = now()
                 WHERE id = :id""")
                .param("id", s.id()).param("status", s.status().name()).param("start", MembershipJdbc.odt(s.currentPeriodStart()))
                .param("end", MembershipJdbc.odt(s.currentPeriodEnd())).param("cancel", s.cancelAtPeriodEnd())
                .param("notified", MembershipJdbc.odt(s.expiringNotifiedAt())).update();
    }

    /** ¿Creó el alta la cuenta de esta suscripción? (se une a la transacción del llamador, bajo el bloqueo de la fila). */
    @Transactional(readOnly = true)
    public boolean createdAccount(UUID id) {
        return jdbc.sql("SELECT created_account FROM member_subscription WHERE id = :id").param("id", id).query(Boolean.class).optional().orElse(false);
    }

    @Transactional
    public void attachPayPal(UUID id, String paypalSubscriptionId, String paypalPlanId) {
        jdbc.sql("UPDATE member_subscription SET paypal_subscription_id = :pp, paypal_plan_id = :plan, updated_at = now() WHERE id = :id")
                .param("pp", paypalSubscriptionId).param("plan", paypalPlanId).param("id", id).update();
    }

    @Transactional(readOnly = true)
    public Optional<MemberSub> byId(UUID id) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE id = :id").param("id", id).query(MemberSubscriptionStore::map).optional();
    }

    @Transactional(readOnly = true)
    public Optional<MemberSub> byPayPalId(String paypalId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE paypal_subscription_id = :p").param("p", paypalId).query(MemberSubscriptionStore::map).optional();
    }

    /** La abierta (PENDING, ACTIVE o PAST_DUE) del usuario en la institución: como mucho una (member_sub_one_open). */
    @Transactional(readOnly = true)
    public Optional<MemberSub> openOf(UUID tenantId, UUID userId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND user_id = :u AND status IN ('PENDING','ACTIVE','PAST_DUE')")
                .param("t", tenantId).param("u", userId).query(MemberSubscriptionStore::map).optional();
    }

    /** La más reciente del usuario, abierta o no («Mi membresía» muestra también una vencida). */
    @Transactional(readOnly = true)
    public Optional<MemberSub> latestOf(UUID tenantId, UUID userId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND user_id = :u ORDER BY created_at DESC, id LIMIT 1")
                .param("t", tenantId).param("u", userId).query(MemberSubscriptionStore::map).optional();
    }

    @Transactional(readOnly = true)
    public List<MemberSub> activeOrPastDue(UUID tenantId) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND status IN ('ACTIVE','PAST_DUE') ORDER BY user_id")
                .param("t", tenantId).query(MemberSubscriptionStore::map).list();
    }

    /**
     * Candidatas del barrido (todas las instituciones): las PENDING, las de PayPal abiertas y las marcadas para terminar, en rotación
     * justa: primero las nunca barridas y después las barridas hace más tiempo ({@code swept_at}, que el barrido marca tras cada fila,
     * cambie o no). Sin prioridad para las marcadas: filas que no cambian nunca acapararían el límite y dejarían sin barrer al resto.
     */
    @Transactional(readOnly = true)
    public List<MemberSub> openForSweep(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE status IN ('PENDING','ACTIVE','PAST_DUE')"
                        + " AND (source = 'PAYPAL' OR status = 'PENDING' OR cancel_at_period_end) ORDER BY swept_at ASC NULLS FIRST, id LIMIT :l")
                .param("l", limit).query(MemberSubscriptionStore::map).list();
    }

    /** Fila ya barrida en esta pasada: solo mueve la rotación (no toca estado, {@code updated_at} ni bloqueos). Transacción corta propia. */
    @Transactional
    public void markSwept(UUID id) {
        jdbc.sql("UPDATE member_subscription SET swept_at = now() WHERE id = :id").param("id", id).update();
    }

    /** Altas de la institución en la última hora (límite por institución, cuenta en BD: vale entre réplicas). */
    @Transactional(readOnly = true)
    public int createdLastHour(UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM member_subscription WHERE tenant_id = :t AND created_at > now() - interval '1 hour'")
                .param("t", tenantId).query(Integer.class).single();
    }

    /** Altas públicas de la institución desde la misma IP (por su huella) en la última hora (tope por IP, cuenta en BD). */
    @Transactional(readOnly = true)
    public int createdLastHourFromIp(UUID tenantId, String clientIpHash) {
        return jdbc.sql("SELECT count(*) FROM member_subscription WHERE tenant_id = :t AND client_ip_hash = :h AND created_at > now() - interval '1 hour'")
                .param("t", tenantId).param("h", clientIpHash).query(Integer.class).single();
    }

    @Transactional(readOnly = true)
    public List<MemberSub> page(UUID tenantId, SubscriptionStatus status, int page, int size) {
        return jdbc.sql("SELECT " + COLS + " FROM member_subscription WHERE tenant_id = :t AND (CAST(:s AS text) IS NULL OR status = CAST(:s AS text))"
                        + " ORDER BY created_at DESC, id OFFSET :off LIMIT :size")
                .param("t", tenantId).param("s", status == null ? null : status.name(), Types.VARCHAR)
                .param("off", (long) Math.max(0, page) * size).param("size", size).query(MemberSubscriptionStore::map).list();
    }

    @Transactional(readOnly = true)
    public long count(UUID tenantId, SubscriptionStatus status) {
        return jdbc.sql("SELECT count(*) FROM member_subscription WHERE tenant_id = :t AND (CAST(:s AS text) IS NULL OR status = CAST(:s AS text))")
                .param("t", tenantId).param("s", status == null ? null : status.name(), Types.VARCHAR).query(Long.class).single();
    }

    /** Ingreso mensual recurrente: precio de las suscripciones de PayPal vigentes que se renovarán (no marcadas para terminar). */
    @Transactional(readOnly = true)
    public long mrrCents(UUID tenantId) {
        return jdbc.sql("""
                SELECT coalesce(sum(price_cents), 0) FROM member_subscription
                 WHERE tenant_id = :t AND source = 'PAYPAL' AND status IN ('ACTIVE','PAST_DUE') AND NOT cancel_at_period_end""")
                .param("t", tenantId).query(Long.class).single();
    }

    /** Se une a la transacción del llamador (p. ej. la de billing que marca el pago reembolsado). */
    @Transactional(readOnly = true)
    public Optional<PaymentOwner> paymentOwner(UUID paymentId) {
        return jdbc.sql(OWNER + " WHERE p.id = :id").param("id", paymentId).query(MemberSubscriptionStore::owner).optional();
    }

    /** Dueño del cobro de una venta de PayPal ya registrada (de cualquier tipo), si existe. */
    @Transactional(readOnly = true)
    public Optional<PaymentOwner> saleOwner(String paypalSaleId) {
        return jdbc.sql(OWNER + " WHERE p.paypal_sale_id = :s").param("s", paypalSaleId).query(MemberSubscriptionStore::owner).optional();
    }

    private static PaymentOwner owner(ResultSet rs, int n) throws SQLException {
        return new PaymentOwner(rs.getObject("id", UUID.class), rs.getObject("payment_tenant", UUID.class), rs.getObject("member_subscription_id", UUID.class),
                rs.getObject("sub_tenant", UUID.class));
    }

    /**
     * Serializa las altas de una institución hasta el fin de la transacción, para que el tope por hora se cuente y se respete de forma
     * atómica. Candado de institución que se toma justo antes de recontar e insertar (después del de plazas de billing, si lo hubo, y
     * nunca con un candado de suscripción ({@link #lock}) ya tomado), así que solo se retiene lo que dura ese recuento.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockJoins(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('membership:join:' || :t, 0))").param("t", tenantId.toString()).query().singleRow();
    }

    /** Serializa las escrituras sobre una suscripción de miembro (retorno, webhook, repaso, baja) hasta el fin de la transacción. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(UUID id) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('membership:sub:' || :id, 0))").param("id", id.toString()).query().singleRow();
    }
}
