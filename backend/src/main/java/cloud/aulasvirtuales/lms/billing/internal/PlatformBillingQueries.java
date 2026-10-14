package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import cloud.aulasvirtuales.lms.billing.SubscriptionSource;
import cloud.aulasvirtuales.lms.billing.SubscriptionStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Listados del portal entre instituciones (tablas globales). El conteo de usuarios sale de {@code Entitlements} (RLS). */
@Component
public class PlatformBillingQueries {

    public record TenantRow(UUID tenantId, String slug, String name, String planCode, SubscriptionPeriod period, SubscriptionSource source, SubscriptionStatus status,
                            Instant currentPeriodEnd, boolean cancelAtPeriodEnd, Integer maxUsers) { }
    public record PaymentRow(UUID id, UUID tenantId, String tenantSlug, String planCode, int amountCents, String status, Instant paidAt, Instant refundedAt) { }

    private static final String ROOT_TENANT = "00000000-0000-0000-0000-000000000000";

    private final JdbcClient jdbc;

    PlatformBillingQueries(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    /**
     * Suscripción vigente por institución (la de effective_from mayor entre ACTIVE/PAST_DUE ya efectivas) o FREE. {@code status=FREE} filtra
     * sin suscripción. Los filtros opcionales llevan CAST explícito: con parámetro nulo PostgreSQL no infiere el tipo.
     */
    @Transactional(readOnly = true)
    public List<TenantRow> subscriptions(String status, String query, int page, int size) {
        return select(status, query, null, page, size);
    }

    /** La fila de una institución (de cualquier estado, salvo la raíz de plataforma), o vacío si no existe. */
    @Transactional(readOnly = true)
    public Optional<TenantRow> tenantRow(UUID tenantId) {
        return select(null, null, tenantId, 0, 1).stream().findFirst();
    }

    private List<TenantRow> select(String status, String query, UUID tenantId, int page, int size) {
        return jdbc.sql("""
                WITH cur AS (
                  SELECT DISTINCT ON (s.tenant_id) s.* FROM tenant_subscription s
                   WHERE s.status IN ('ACTIVE','PAST_DUE') AND s.effective_from <= now()
                   ORDER BY s.tenant_id, s.effective_from DESC)
                SELECT t.id, t.slug, t.name, coalesce(p.code, 'FREE') AS plan_code, cur.period, cur.source, cur.status, cur.current_period_end,
                       coalesce(cur.cancel_at_period_end, false) AS cancel, coalesce(p.max_users, (SELECT max_users FROM billing_plan WHERE kind = 'FREE')) AS max_users
                  FROM tenant t LEFT JOIN cur ON cur.tenant_id = t.id LEFT JOIN billing_plan p ON p.id = cur.plan_id
                 WHERE t.id <> '%s'
                   AND (CAST(:tid AS uuid) IS NOT NULL OR t.status = 'ACTIVE')
                   AND (CAST(:tid AS uuid) IS NULL OR t.id = CAST(:tid AS uuid))
                   AND (CAST(:status AS text) IS NULL OR (CAST(:status AS text) = 'FREE' AND cur.id IS NULL) OR cur.status = CAST(:status AS text))
                   AND (CAST(:q AS text) IS NULL OR t.slug ILIKE '%%' || CAST(:q AS text) || '%%' ESCAPE '\\' OR t.name ILIKE '%%' || CAST(:q AS text) || '%%' ESCAPE '\\')
                 ORDER BY t.name, t.id OFFSET :off LIMIT :size""".formatted(ROOT_TENANT))
                .param("tid", tenantId, java.sql.Types.OTHER).param("status", status, java.sql.Types.VARCHAR)
                .param("q", escapeLike(query), java.sql.Types.VARCHAR).param("off", (long) page * size).param("size", size)
                .query((rs, n) -> new TenantRow(rs.getObject("id", UUID.class), rs.getString("slug"), rs.getString("name"), rs.getString("plan_code"),
                        rs.getString("period") == null ? null : SubscriptionPeriod.valueOf(rs.getString("period")),
                        rs.getString("source") == null ? null : SubscriptionSource.valueOf(rs.getString("source")),
                        rs.getString("status") == null ? null : SubscriptionStatus.valueOf(rs.getString("status")),
                        SubscriptionStore.ts(rs, "current_period_end"), rs.getBoolean("cancel"), rs.getObject("max_users", Integer.class))).list();
    }

    @Transactional(readOnly = true)
    public List<PaymentRow> payments(Instant from, Instant to, UUID tenantId, int page, int size) {
        return jdbc.sql("""
                SELECT b.id, b.tenant_id, t.slug, p.code AS plan_code, b.amount_cents, b.status, b.paid_at, b.refunded_at
                  FROM billing_payment b JOIN tenant t ON t.id = b.tenant_id
                  LEFT JOIN tenant_subscription s ON s.id = b.subscription_id LEFT JOIN billing_plan p ON p.id = s.plan_id
                 WHERE b.kind = 'PLATFORM_PLAN'
                   AND (CAST(:from AS timestamptz) IS NULL OR b.paid_at >= CAST(:from AS timestamptz))
                   AND (CAST(:to AS timestamptz) IS NULL OR b.paid_at < CAST(:to AS timestamptz))
                   AND (CAST(:t AS uuid) IS NULL OR b.tenant_id = CAST(:t AS uuid))
                 ORDER BY b.paid_at DESC, b.id OFFSET :off LIMIT :size""")
                .param("from", SubscriptionStore.odt(from), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("to", SubscriptionStore.odt(to), java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("t", tenantId, java.sql.Types.OTHER).param("off", (long) page * size).param("size", size)
                .query((rs, n) -> new PaymentRow(rs.getObject("id", UUID.class), rs.getObject("tenant_id", UUID.class), rs.getString("slug"), rs.getString("plan_code"),
                        rs.getInt("amount_cents"), rs.getString("status"), SubscriptionStore.ts(rs, "paid_at"), SubscriptionStore.ts(rs, "refunded_at"))).list();
    }

    private static String escapeLike(String s) {
        return s == null ? null : s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
