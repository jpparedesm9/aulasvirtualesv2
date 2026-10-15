package cloud.aulasvirtuales.lms.membership.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Oferta de membresía de cada institución ({@code membership_offer}, tabla global). */
@Component
public class MembershipOfferStore {

    public record Offer(UUID tenantId, boolean enabled, int priceCents, String title, String benefits, String paypalPlanId, Integer paypalPlanPrice,
                        Instant updatedAt) {
        public static Offer empty(UUID tenantId) { return new Offer(tenantId, false, 0, null, null, null, null, null); }
    }

    private final JdbcClient jdbc;

    MembershipOfferStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    static Offer map(ResultSet rs, int n) throws SQLException {
        return new Offer(rs.getObject("tenant_id", UUID.class), rs.getBoolean("enabled"), rs.getInt("price_cents"), rs.getString("title"),
                rs.getString("benefits"), rs.getString("paypal_plan_id"), rs.getObject("paypal_plan_price", Integer.class), MembershipJdbc.ts(rs, "updated_at"));
    }

    @Transactional(readOnly = true)
    public Optional<Offer> find(UUID tenantId) {
        return jdbc.sql("SELECT tenant_id, enabled, price_cents, title, benefits, paypal_plan_id, paypal_plan_price, updated_at FROM membership_offer WHERE tenant_id = :t")
                .param("t", tenantId).query(MembershipOfferStore::map).optional();
    }

    /** Sin fila: oferta cerrada de precio 0. */
    public Offer get(UUID tenantId) { return find(tenantId).orElse(Offer.empty(tenantId)); }

    /** Crea o edita la oferta. Cambiar el precio anula el plan de PayPal (el siguiente alta crea otro; los miembros conservan el suyo). */
    @Transactional
    public void upsert(UUID tenantId, boolean enabled, int priceCents, String title, String benefits) {
        jdbc.sql("""
                INSERT INTO membership_offer (tenant_id, enabled, price_cents, title, benefits) VALUES (:t, :enabled, :price, :title, :benefits)
                ON CONFLICT (tenant_id) DO UPDATE SET enabled = EXCLUDED.enabled, price_cents = EXCLUDED.price_cents, title = EXCLUDED.title,
                    benefits = EXCLUDED.benefits,
                    paypal_plan_id = CASE WHEN membership_offer.price_cents = EXCLUDED.price_cents THEN membership_offer.paypal_plan_id END,
                    paypal_plan_price = CASE WHEN membership_offer.price_cents = EXCLUDED.price_cents THEN membership_offer.paypal_plan_price END,
                    updated_at = now()""")
                .param("t", tenantId).param("enabled", enabled).param("price", priceCents).param("title", title).param("benefits", benefits).update();
    }

    /** Guarda el plan de PayPal solo si el precio sigue siendo {@code priceCents} (R5); {@code false} si cambió mientras se creaba. */
    @Transactional
    public boolean setPayPalPlan(UUID tenantId, int priceCents, String paypalPlanId) {
        return jdbc.sql("UPDATE membership_offer SET paypal_plan_id = :p, paypal_plan_price = :price, updated_at = now() WHERE tenant_id = :t AND price_cents = :price")
                .param("p", paypalPlanId).param("price", priceCents).param("t", tenantId).update() == 1;
    }
}
