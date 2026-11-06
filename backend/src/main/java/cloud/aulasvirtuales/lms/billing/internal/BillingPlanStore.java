package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.PlanKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Catálogo de planes ({@code billing_plan}, tabla global). */
@Component
public class BillingPlanStore {

    /** Cupos mensuales (v2): nulo = sin límite. {@code maxUsers} son usuarios activos al mes. {@code commissionPct} nulo = el ajuste global. */
    public record Quotas(Integer aiCallsMonth, Integer meetingMinutesMonth, Integer recordingMinutesMonth, Integer transcriptionMinutesMonth, Integer videoGb,
                         Integer commissionPct, boolean customDomain) {
        public static final Quotas UNLIMITED = new Quotas(null, null, null, null, null, null, false);
    }

    public record Plan(UUID id, String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, boolean annualAllowed,
                       boolean active, int sortOrder, String description, String paypalPlanMonthlyId, String paypalPlanAnnualId, Quotas quotas) {
        /** Plan sin cupos (compatibilidad con el código anterior a v2). */
        public Plan(UUID id, String code, String name, PlanKind kind, Integer maxUsers, int monthlyPriceCents, boolean annualAllowed,
                    boolean active, int sortOrder, String description, String paypalPlanMonthlyId, String paypalPlanAnnualId) {
            this(id, code, name, kind, maxUsers, monthlyPriceCents, annualAllowed, active, sortOrder, description, paypalPlanMonthlyId, paypalPlanAnnualId, Quotas.UNLIMITED);
        }
        public Plan withQuotas(Quotas q) {
            return new Plan(id, code, name, kind, maxUsers, monthlyPriceCents, annualAllowed, active, sortOrder, description, paypalPlanMonthlyId, paypalPlanAnnualId, q);
        }
    }

    private static final String COLS = "id, code, name, kind, max_users, monthly_price_cents, annual_allowed, active, sort_order, description, paypal_plan_monthly_id, paypal_plan_annual_id, "
            + "ai_calls_month, meeting_minutes_month, recording_minutes_month, transcription_minutes_month, video_gb, commission_pct, custom_domain";
    private final JdbcClient jdbc;

    BillingPlanStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Plan map(ResultSet rs, int n) throws SQLException {
        return new Plan(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"), PlanKind.valueOf(rs.getString("kind")),
                rs.getObject("max_users", Integer.class), rs.getInt("monthly_price_cents"), rs.getBoolean("annual_allowed"), rs.getBoolean("active"),
                rs.getInt("sort_order"), rs.getString("description"), rs.getString("paypal_plan_monthly_id"), rs.getString("paypal_plan_annual_id"),
                new Quotas(rs.getObject("ai_calls_month", Integer.class), rs.getObject("meeting_minutes_month", Integer.class), rs.getObject("recording_minutes_month", Integer.class),
                        rs.getObject("transcription_minutes_month", Integer.class), rs.getObject("video_gb", Integer.class), rs.getObject("commission_pct", Integer.class),
                        rs.getBoolean("custom_domain")));
    }

    @Transactional(readOnly = true)
    public List<Plan> all() { return jdbc.sql("SELECT " + COLS + " FROM billing_plan ORDER BY sort_order, code").query(BillingPlanStore::map).list(); }

    @Transactional(readOnly = true)
    public Optional<Plan> byCode(String code) { return jdbc.sql("SELECT " + COLS + " FROM billing_plan WHERE code = :c").param("c", code).query(BillingPlanStore::map).optional(); }

    @Transactional(readOnly = true)
    public Optional<Plan> byId(UUID id) { return jdbc.sql("SELECT " + COLS + " FROM billing_plan WHERE id = :id").param("id", id).query(BillingPlanStore::map).optional(); }

    @Transactional(readOnly = true)
    public Plan free() { return jdbc.sql("SELECT " + COLS + " FROM billing_plan WHERE kind = 'FREE'").query(BillingPlanStore::map).single(); }

    @Transactional
    public void insert(Plan p) {
        jdbc.sql("""
                INSERT INTO billing_plan (id, code, name, kind, max_users, monthly_price_cents, annual_allowed, active, sort_order, description,
                                          ai_calls_month, meeting_minutes_month, recording_minutes_month, transcription_minutes_month, video_gb, commission_pct, custom_domain)
                VALUES (:id, :code, :name, :kind, :max, :price, :annual, :active, :sort, :desc, :ai, :meet, :rec, :trans, :video, :fee, :domain)""")
                .param("id", p.id()).param("code", p.code()).param("name", p.name()).param("kind", p.kind().name()).param("max", p.maxUsers())
                .param("price", p.monthlyPriceCents()).param("annual", p.annualAllowed()).param("active", p.active()).param("sort", p.sortOrder())
                .param("desc", p.description()).param("ai", p.quotas().aiCallsMonth()).param("meet", p.quotas().meetingMinutesMonth()).param("rec", p.quotas().recordingMinutesMonth())
                .param("trans", p.quotas().transcriptionMinutesMonth()).param("video", p.quotas().videoGb()).param("fee", p.quotas().commissionPct())
                .param("domain", p.quotas().customDomain()).update();
    }

    /** Edita nombre, tope, precio, anual, activo, orden y descripción. Con {@code priceChanged} anula los ids de PayPal (spec §5). */
    @Transactional
    public void update(Plan p, boolean priceChanged) {
        jdbc.sql("""
                UPDATE billing_plan SET name = :name, max_users = :max, monthly_price_cents = :price, annual_allowed = :annual, active = :active,
                       sort_order = :sort, description = :desc, updated_at = now(),
                       ai_calls_month = :ai, meeting_minutes_month = :meet, recording_minutes_month = :rec, transcription_minutes_month = :trans,
                       video_gb = :video, commission_pct = :fee, custom_domain = :domain,
                       paypal_plan_monthly_id = CASE WHEN :reset THEN NULL ELSE paypal_plan_monthly_id END,
                       paypal_plan_annual_id  = CASE WHEN :reset THEN NULL ELSE paypal_plan_annual_id END
                 WHERE id = :id""")
                .param("id", p.id()).param("name", p.name()).param("max", p.maxUsers()).param("price", p.monthlyPriceCents()).param("annual", p.annualAllowed())
                .param("active", p.active()).param("sort", p.sortOrder()).param("desc", p.description()).param("reset", priceChanged)
                .param("ai", p.quotas().aiCallsMonth()).param("meet", p.quotas().meetingMinutesMonth()).param("rec", p.quotas().recordingMinutesMonth())
                .param("trans", p.quotas().transcriptionMinutesMonth()).param("video", p.quotas().videoGb()).param("fee", p.quotas().commissionPct())
                .param("domain", p.quotas().customDomain()).update();
    }

    @Transactional
    public void setPayPalPlanId(UUID planId, boolean annual, String paypalPlanId) {
        String col = annual ? "paypal_plan_annual_id" : "paypal_plan_monthly_id";
        jdbc.sql("UPDATE billing_plan SET " + col + " = :p, updated_at = now() WHERE id = :id").param("p", paypalPlanId).param("id", planId).update();
    }

    /** Cambió el descuento anual: ningún plan anual de PayPal sigue valiendo. */
    @Transactional
    public void clearAnnualPayPalIds() { jdbc.sql("UPDATE billing_plan SET paypal_plan_annual_id = NULL, updated_at = now()").update(); }

    /**
     * Cambió el entorno de PayPal (modo o cliente): ningún plan mensual ni anual de PayPal sigue valiendo. Toma el mismo bloqueo global
     * que la creación perezosa del producto para no cruzarse con ella.
     */
    @Transactional
    public void clearAllPayPalIds() {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:paypal-product', 0))").query().singleRow();
        jdbc.sql("UPDATE billing_plan SET paypal_plan_monthly_id = NULL, paypal_plan_annual_id = NULL, updated_at = now() "
                + "WHERE paypal_plan_monthly_id IS NOT NULL OR paypal_plan_annual_id IS NOT NULL").update();
    }

    /** Serializa la creación perezosa del plan en PayPal entre réplicas (spec §5). Exige transacción. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void lock(UUID planId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('billing:plan:' || :id, 0))").param("id", planId.toString()).query().singleRow();
    }
}
