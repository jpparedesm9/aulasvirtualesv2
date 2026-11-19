package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CancelOrigin;
import cloud.aulasvirtuales.lms.billing.Cancellation;
import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Suscripciones ({@code tenant_subscription}, tabla global) y el conteo de usuarios de una institución. */
@Component
public class SubscriptionStore {

    /** @param cancellation datos de la baja; nulo si no se pidió. Solo los escriben {@code requestCancel}, {@code confirmCancel} e {@code insert} */
    public record Sub(UUID id, UUID tenantId, UUID planId, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                      String paypalSubscriptionId, Instant effectiveFrom, Instant currentPeriodStart, Instant currentPeriodEnd,
                      boolean cancelAtPeriodEnd, UUID couponId, UUID replacesId, Instant expiringNotifiedAt, String note, UUID createdBy,
                      Instant createdAt, Instant updatedAt, Cancellation cancellation) {
        /** Sin baja pedida. */
        public Sub(UUID id, UUID tenantId, UUID planId, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                   String paypalSubscriptionId, Instant effectiveFrom, Instant currentPeriodStart, Instant currentPeriodEnd,
                   boolean cancelAtPeriodEnd, UUID couponId, UUID replacesId, Instant expiringNotifiedAt, String note, UUID createdBy,
                   Instant createdAt, Instant updatedAt) {
            this(id, tenantId, planId, period, source, status, paypalSubscriptionId, effectiveFrom, currentPeriodStart, currentPeriodEnd,
                    cancelAtPeriodEnd, couponId, replacesId, expiringNotifiedAt, note, createdBy, createdAt, updatedAt, null);
        }
        public Sub with(SubscriptionStatus status, Instant start, Instant end, boolean cancel) {
            return new Sub(id, tenantId, planId, period, source, status, paypalSubscriptionId, effectiveFrom, start, end, cancel, couponId,
                    replacesId, expiringNotifiedAt, note, createdBy, createdAt, Instant.now(), cancellation);
        }
        public Sub withEffectiveFrom(Instant from) {
            return new Sub(id, tenantId, planId, period, source, status, paypalSubscriptionId, from, currentPeriodStart, currentPeriodEnd,
                    cancelAtPeriodEnd, couponId, replacesId, expiringNotifiedAt, note, createdBy, createdAt, Instant.now(), cancellation);
        }
        public Sub withExpiringNotified(Instant at) {
            return new Sub(id, tenantId, planId, period, source, status, paypalSubscriptionId, effectiveFrom, currentPeriodStart, currentPeriodEnd,
                    cancelAtPeriodEnd, couponId, replacesId, at, note, createdBy, createdAt, Instant.now(), cancellation);
        }
    }

    private static final String COLS = """
            id, tenant_id, plan_id, period, source, status, paypal_subscription_id, effective_from, current_period_start, current_period_end,
            cancel_at_period_end, coupon_id, replaces_id, expiring_notified_at, note, created_by, created_at, updated_at, cancel_requested_at,
            cancel_origin, cancel_reason_code, cancel_reason_text, cancel_actor, cancel_note, cancel_confirmed_at""";
    private final JdbcClient jdbc;

    SubscriptionStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Instant ts(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
    static OffsetDateTime odt(Instant i) { return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC); }

    static Sub map(ResultSet rs, int n) throws SQLException {
        return new Sub(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getObject("plan_id", UUID.class),
                SubscriptionPeriod.valueOf(rs.getString("period")), SubscriptionSource.valueOf(rs.getString("source")),
                SubscriptionStatus.valueOf(rs.getString("status")), rs.getString("paypal_subscription_id"), ts(rs, "effective_from"),
                ts(rs, "current_period_start"), ts(rs, "current_period_end"), rs.getBoolean("cancel_at_period_end"),
                rs.getObject("coupon_id", UUID.class), rs.getObject("replaces_id", UUID.class), ts(rs, "expiring_notified_at"),
                rs.getString("note"), rs.getObject("created_by", UUID.class), ts(rs, "created_at"), ts(rs, "updated_at"),
                cancellation(rs));
    }

    /** Los datos de la baja de la fila, o nulo si nunca se pidió ({@code cancel_requested_at} nulo). */
    private static Cancellation cancellation(ResultSet rs) throws SQLException {
        Instant requested = ts(rs, "cancel_requested_at");
        if (requested == null) return null;
        String origin = rs.getString("cancel_origin");
        return new Cancellation(requested, origin == null ? null : CancelOrigin.valueOf(origin), rs.getString("cancel_reason_code"),
                rs.getString("cancel_reason_text"), rs.getObject("cancel_actor", UUID.class), rs.getString("cancel_note"), ts(rs, "cancel_confirmed_at"));
    }

    /** Parámetros de las columnas {@code cancel_*} (todos nulos si no hay baja). */
    private static Map<String, Object> cancelParams(Cancellation c) {
        Map<String, Object> p = new HashMap<>();
        p.put("cRequested", c == null ? null : odt(c.requestedAt()));
        p.put("cOrigin", c == null || c.origin() == null ? null : c.origin().name());
        p.put("cCode", c == null ? null : c.reasonCode());
        p.put("cText", c == null ? null : c.reasonText());
        p.put("cActor", c == null ? null : c.actor());
        p.put("cNote", c == null ? null : c.note());
        p.put("cConfirmed", c == null ? null : odt(c.confirmedAt()));
        return p;
    }

    @Transactional
    public UUID insert(Sub s) {
        jdbc.sql("""
                INSERT INTO tenant_subscription (id, tenant_id, plan_id, period, source, status, paypal_subscription_id, effective_from,
                    current_period_start, current_period_end, cancel_at_period_end, coupon_id, replaces_id, note, created_by,
                    cancel_requested_at, cancel_origin, cancel_reason_code, cancel_reason_text, cancel_actor, cancel_note, cancel_confirmed_at)
                VALUES (:id, :tenant, :plan, :period, :source, :status, :pp, :from, :start, :end, :cancel, :coupon, :replaces, :note, :by,
                    :cRequested, :cOrigin, :cCode, :cText, :cActor, :cNote, :cConfirmed)""")
                .params(cancelParams(s.cancellation()))
                .param("id", s.id()).param("tenant", s.tenantId()).param("plan", s.planId()).param("period", s.period().name())
                .param("source", s.source().name()).param("status", s.status().name()).param("pp", s.paypalSubscriptionId())
                .param("from", odt(s.effectiveFrom())).param("start", odt(s.currentPeriodStart())).param("end", odt(s.currentPeriodEnd()))
                .param("cancel", s.cancelAtPeriodEnd()).param("coupon", s.couponId()).param("replaces", s.replacesId()).param("note", s.note())
                .param("by", s.createdBy()).update();
        return s.id();
    }

    /** No escribe {@code cancel_*}: los fijan solo {@code requestCancel}, {@code confirmCancel} e {@code insert}. */
    @Transactional
    public void update(Sub s) {
        jdbc.sql("""
                UPDATE tenant_subscription SET status = :status, effective_from = :from, current_period_start = :start, current_period_end = :end,
                       cancel_at_period_end = :cancel, expiring_notified_at = :notified, updated_at = now()
                 WHERE id = :id""")
                .param("id", s.id()).param("status", s.status().name()).param("from", odt(s.effectiveFrom())).param("start", odt(s.currentPeriodStart()))
                .param("end", odt(s.currentPeriodEnd())).param("cancel", s.cancelAtPeriodEnd()).param("notified", odt(s.expiringNotifiedAt())).update();
    }

    /**
     * Registra la baja y marca la suscripción para terminar al fin del periodo, en una sola sentencia. Solo escribe si aún no hay baja
     * pedida ({@code cancel_requested_at IS NULL}): la segunda petición no pisa a la primera. {@code true} si escribió.
     */
    @Transactional
    public boolean requestCancel(UUID id, Cancellation c) {
        return jdbc.sql("""
                UPDATE tenant_subscription SET cancel_at_period_end = true, cancel_requested_at = :cRequested, cancel_origin = :cOrigin,
                       cancel_reason_code = :cCode, cancel_reason_text = :cText, cancel_actor = :cActor, cancel_note = :cNote,
                       cancel_confirmed_at = :cConfirmed, updated_at = now()
                 WHERE id = :id AND cancel_requested_at IS NULL""")
                .params(cancelParams(c)).param("id", id).update() == 1;
    }

    /**
     * Retira la baja registrada (columnas {@code cancel_*} a nulo y sin marca de fin de periodo). Solo para suscripciones que no cobra
     * nadie por su cuenta: un nuevo pago prepago de PagoPlux del mismo plan deja sin efecto la baja anterior.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void clearCancel(UUID id) {
        jdbc.sql("""
                UPDATE tenant_subscription SET cancel_at_period_end = false, cancel_requested_at = NULL, cancel_origin = NULL, cancel_reason_code = NULL,
                       cancel_reason_text = NULL, cancel_actor = NULL, cancel_note = NULL, cancel_confirmed_at = NULL, updated_at = now()
                 WHERE id = :id AND source <> 'PAYPAL'""").param("id", id).update();
    }

    /** Anota que la baja ya consta en PayPal. Solo si hay baja pedida y sin confirmar. */
    @Transactional
    public void confirmCancel(UUID id, Instant at) {
        jdbc.sql("UPDATE tenant_subscription SET cancel_confirmed_at = :at, updated_at = now() WHERE id = :id AND cancel_requested_at IS NOT NULL AND cancel_confirmed_at IS NULL")
                .param("at", odt(at)).param("id", id).update();
    }

    /** Abiertas de PayPal con id, con baja pedida y aún sin confirmar en PayPal, las pedidas hace más tiempo primero. */
    @Transactional(readOnly = true)
    public List<Sub> pendingCancels(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE status IN ('PENDING','ACTIVE','PAST_DUE') AND source = 'PAYPAL'"
                        + " AND paypal_subscription_id IS NOT NULL AND cancel_requested_at IS NOT NULL AND cancel_confirmed_at IS NULL"
                        + " ORDER BY cancel_requested_at, id LIMIT :l")
                .param("l", limit).query(SubscriptionStore::map).list();
    }

    @Transactional(readOnly = true)
    public Optional<Sub> byId(UUID id) { return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE id = :id").param("id", id).query(SubscriptionStore::map).optional(); }

    @Transactional(readOnly = true)
    public Optional<Sub> byPayPalId(String paypalId) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE paypal_subscription_id = :p").param("p", paypalId).query(SubscriptionStore::map).optional();
    }

    /** No terminales (PENDING, ACTIVE, PAST_DUE) de la institución, las más recientes primero. */
    @Transactional(readOnly = true)
    public List<Sub> openOf(UUID tenantId) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE tenant_id = :t AND status IN ('PENDING','ACTIVE','PAST_DUE') ORDER BY effective_from DESC")
                .param("t", tenantId).query(SubscriptionStore::map).list();
    }

    /** La que rige ahora: ACTIVE o PAST_DUE con effective_from <= now, la de effective_from mayor. */
    @Transactional(readOnly = true)
    public Optional<Sub> currentOf(UUID tenantId, Instant now) {
        return jdbc.sql(("SELECT " + COLS + " FROM tenant_subscription WHERE tenant_id = :t AND status IN ('ACTIVE','PAST_DUE') AND effective_from <= :now"
                + " ORDER BY effective_from DESC LIMIT 1"))
                .param("t", tenantId).param("now", odt(now)).query(SubscriptionStore::map).optional();
    }

    /**
     * La programada para después (cambio de plan a fin de periodo ya aprobado en PayPal): ACTIVE con effective_from > now. Una PENDING no
     * es un cambio programado sino una aprobación a medias: la expone {@link SubscriptionService#overview} como {@code pending}.
     */
    @Transactional(readOnly = true)
    public Optional<Sub> scheduledOf(UUID tenantId, Instant now) {
        return jdbc.sql(("SELECT " + COLS + " FROM tenant_subscription WHERE tenant_id = :t AND status = 'ACTIVE' AND effective_from > :now"
                + " ORDER BY effective_from ASC LIMIT 1"))
                .param("t", tenantId).param("now", odt(now)).query(SubscriptionStore::map).optional();
    }

    /**
     * Abiertas de PayPal para el repaso: primero las marcadas {@code cancel_at_period_end} (programadas y sustituidas cuya baja en PayPal
     * falló, y PENDING que no se pudo leer al retirarlas: solo el repaso las reintenta) y después, las menos recién tocadas. Una PENDING
     * sin aprobar se cierra localmente sin baja en PayPal (R22), así que los checkouts abandonados no se acumulan aquí.
     */
    @Transactional(readOnly = true)
    public List<Sub> openPayPal(int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE source = 'PAYPAL' AND status IN ('PENDING','ACTIVE','PAST_DUE')"
                + " ORDER BY cancel_at_period_end DESC, updated_at ASC LIMIT :l")
                .param("l", limit).query(SubscriptionStore::map).list();
    }

    /** Cupón y manual vigentes: vencen por fecha, sin PayPal (repaso, Tarea 8). */
    @Transactional(readOnly = true)
    public List<Sub> openNonPayPal() {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE source <> 'PAYPAL' AND status IN ('ACTIVE','PAST_DUE') ORDER BY current_period_end ASC")
                .query(SubscriptionStore::map).list();
    }

    /** Historial de la institución (todas las suscripciones, también las terminales), las más recientes primero. */
    @Transactional(readOnly = true)
    public List<Sub> historyOf(UUID tenantId, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM tenant_subscription WHERE tenant_id = :t ORDER BY created_at DESC LIMIT :l")
                .param("t", tenantId).param("l", limit).query(SubscriptionStore::map).list();
    }

    /** Usuarios que cuentan para el tope: ACTIVE o PENDING (spec §8). Tabla con RLS: la conexión debe llevar la institución. */
    @Transactional(readOnly = true)
    /**
     * Usuarios activos al mes (ADR-0101): cuentas activas o pendientes que iniciaron sesión en los últimos 30 días o se crearon en esos 30 días
     * (así una institución gratuita no puede dar de alta cientos de cuentas «dormidas» y activarlas después).
     */
    public int countActiveUsers(UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM app_user WHERE tenant_id = :t AND status IN ('ACTIVE','PENDING')"
                + " AND (last_login_at >= now() - interval '30 days' OR created_at >= now() - interval '30 days')").param("t", tenantId).query(Integer.class).single();
    }

    /** Serializa las escrituras sobre una suscripción (retorno, webhook, repaso) hasta el fin de la transacción: la segunda relee y no repite. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lock(UUID subscriptionId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:sub:' || :id, 0))").param("id", subscriptionId.toString()).query().singleRow();
    }

    /** Instantes de creación (más antiguo primero, hasta {@code limit}) de las suscripciones de PayPal de la institución en la última hora. */
    @Transactional(readOnly = true)
    public List<Instant> paypalCreatedLastHour(UUID tenantId, int limit) {
        return jdbc.sql("""
                SELECT created_at FROM tenant_subscription WHERE tenant_id = :t AND source = 'PAYPAL' AND created_at > now() - interval '1 hour'
                 ORDER BY created_at ASC LIMIT :l""").param("t", tenantId).param("l", limit).query((rs, n) -> ts(rs, "created_at")).list();
    }

    /** Serializa los cambios que tocan varias suscripciones de una institución (activar, cancelar, conceder). Va antes que el de cada suscripción. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockTenant(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:tenant:' || :t, 0))").param("t", tenantId.toString()).query().singleRow();
    }

    /** Serializa las altas de usuarios de una institución hasta el fin de la transacción (Review Focus 1). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockUsers(UUID tenantId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:users:' || :t, 0))").param("t", tenantId.toString()).query().singleRow();
    }
}
