package cloud.aulasvirtuales.lms.billing.internal;

import cloud.aulasvirtuales.lms.billing.CreditKind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Catálogo de paquetes ({@code billing_addon_pack}): mismo precio para todos los planes, no caducan. */
@Component
public class AddonPackStore {

    public record Pack(String code, String name, CreditKind kind, int units, CreditKind bonusKind, Integer bonusUnits, int priceCents, boolean active, int sortOrder) { }

    private static final String COLS = "code, name, kind, units, bonus_kind, bonus_units, price_cents, active, sort_order";
    private final JdbcClient jdbc;

    AddonPackStore(JdbcTemplate template) { this.jdbc = JdbcClient.create(template); }

    private static Pack map(ResultSet rs, int n) throws SQLException {
        String bonus = rs.getString("bonus_kind");
        return new Pack(rs.getString("code"), rs.getString("name"), CreditKind.valueOf(rs.getString("kind")), rs.getInt("units"),
                bonus == null ? null : CreditKind.valueOf(bonus), rs.getObject("bonus_units", Integer.class), rs.getInt("price_cents"), rs.getBoolean("active"),
                rs.getInt("sort_order"));
    }

    @Transactional(readOnly = true)
    public List<Pack> all() { return jdbc.sql("SELECT " + COLS + " FROM billing_addon_pack ORDER BY sort_order, code").query(AddonPackStore::map).list(); }

    @Transactional(readOnly = true)
    public List<Pack> active() { return all().stream().filter(Pack::active).toList(); }

    @Transactional(readOnly = true)
    public Optional<Pack> byCode(String code) {
        return jdbc.sql("SELECT " + COLS + " FROM billing_addon_pack WHERE code = :c").param("c", code).query(AddonPackStore::map).optional();
    }

    @Transactional
    public void upsert(Pack p) {
        jdbc.sql("""
                INSERT INTO billing_addon_pack (code, name, kind, units, bonus_kind, bonus_units, price_cents, active, sort_order)
                VALUES (:code, :name, :kind, :units, :bk, :bu, :price, :active, :sort)
                ON CONFLICT (code) DO UPDATE SET name = :name, kind = :kind, units = :units, bonus_kind = :bk, bonus_units = :bu, price_cents = :price,
                    active = :active, sort_order = :sort, updated_at = now()""")
                .param("code", p.code()).param("name", p.name()).param("kind", p.kind().name()).param("units", p.units())
                .param("bk", p.bonusKind() == null ? null : p.bonusKind().name()).param("bu", p.bonusUnits()).param("price", p.priceCents())
                .param("active", p.active()).param("sort", p.sortOrder()).update();
    }
}
