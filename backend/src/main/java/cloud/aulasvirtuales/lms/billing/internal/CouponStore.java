package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.SubscriptionPeriod;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Cupones ({@code billing_coupon}) y sus canjes ({@code billing_coupon_redemption}); tablas globales, sin RLS. */
@Component
public class CouponStore {

    public record Coupon(UUID id, String code, UUID planId, SubscriptionPeriod period, int maxRedemptions, int redeemedCount, Instant expiresAt,
                         boolean active, String note, UUID createdBy, Instant createdAt) { }

    private static final String COLS = "id, code, plan_id, period, max_redemptions, redeemed_count, expires_at, active, note, created_by, created_at";
    private final JdbcClient jdbc;

    CouponStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Coupon map(ResultSet rs, int n) throws SQLException {
        return new Coupon(rs.getObject("id", UUID.class), rs.getString("code"), rs.getObject("plan_id", UUID.class), SubscriptionPeriod.valueOf(rs.getString("period")),
                rs.getInt("max_redemptions"), rs.getInt("redeemed_count"), SubscriptionStore.ts(rs, "expires_at"), rs.getBoolean("active"), rs.getString("note"),
                rs.getObject("created_by", UUID.class), SubscriptionStore.ts(rs, "created_at"));
    }

    @Transactional
    public void insert(Coupon c) {
        jdbc.sql("INSERT INTO billing_coupon (id, code, plan_id, period, max_redemptions, expires_at, active, note, created_by) VALUES (:id, :code, :plan, :period, :max, :exp, :active, :note, :by)")
                .param("id", c.id()).param("code", c.code()).param("plan", c.planId()).param("period", c.period().name()).param("max", c.maxRedemptions())
                .param("exp", SubscriptionStore.odt(c.expiresAt())).param("active", c.active()).param("note", c.note()).param("by", c.createdBy()).update();
    }

    /**
     * Cambios parciales (null = sin cambio; {@code clearExpiry} quita la caducidad). Un {@code maxRedemptions} por debajo de lo ya canjeado
     * no se aplica, y lo decide la propia fila para no chocar con un canje concurrente; {@code false} si no hubo fila afectada.
     */
    @Transactional
    public boolean update(UUID id, Boolean active, Instant expiresAt, boolean clearExpiry, Integer maxRedemptions, String note) {
        return jdbc.sql("""
                UPDATE billing_coupon SET active = coalesce(:active, active),
                       expires_at = CASE WHEN :clear THEN NULL ELSE coalesce(:exp, expires_at) END,
                       max_redemptions = coalesce(:max, max_redemptions), note = coalesce(:note, note)
                 WHERE id = :id AND (CAST(:max AS integer) IS NULL OR CAST(:max AS integer) >= redeemed_count)""")
                .param("id", id).param("active", active).param("clear", clearExpiry).param("exp", SubscriptionStore.odt(expiresAt))
                .param("max", maxRedemptions).param("note", note).update() == 1;
    }

    @Transactional(readOnly = true)
    public Optional<Coupon> byCode(String code) { return jdbc.sql("SELECT " + COLS + " FROM billing_coupon WHERE code = :c").param("c", code).query(CouponStore::map).optional(); }

    @Transactional(readOnly = true)
    public Optional<Coupon> byId(UUID id) { return jdbc.sql("SELECT " + COLS + " FROM billing_coupon WHERE id = :id").param("id", id).query(CouponStore::map).optional(); }

    @Transactional(readOnly = true)
    public List<Coupon> all() { return jdbc.sql("SELECT " + COLS + " FROM billing_coupon ORDER BY created_at DESC").query(CouponStore::map).list(); }

    /** Consume un canje de forma atómica; {@code false} si está agotado, inactivo o caducado (el recuento de filas decide). */
    @Transactional
    public boolean consume(UUID id) {
        return jdbc.sql("UPDATE billing_coupon SET redeemed_count = redeemed_count + 1 WHERE id = :id AND active AND redeemed_count < max_redemptions AND (expires_at IS NULL OR expires_at > now())")
                .param("id", id).update() == 1;
    }

    @Transactional
    public boolean insertRedemption(UUID couponId, UUID tenantId, UUID subscriptionId, UUID userId) {
        return jdbc.sql("INSERT INTO billing_coupon_redemption (id, coupon_id, tenant_id, subscription_id, redeemed_by) VALUES (:id, :c, :t, :s, :u) ON CONFLICT (coupon_id, tenant_id) DO NOTHING")
                .param("id", UUID.randomUUID()).param("c", couponId).param("t", tenantId).param("s", subscriptionId).param("u", userId).update() == 1;
    }

    @Transactional(readOnly = true)
    public boolean redeemedBy(UUID couponId, UUID tenantId) {
        return jdbc.sql("SELECT count(*) FROM billing_coupon_redemption WHERE coupon_id = :c AND tenant_id = :t").param("c", couponId).param("t", tenantId).query(Integer.class).single() > 0;
    }
}
