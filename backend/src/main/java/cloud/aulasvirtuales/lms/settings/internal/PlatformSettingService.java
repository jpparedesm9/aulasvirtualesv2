package cloud.aulasvirtuales.lms.settings.internal;

import cloud.aulasvirtuales.lms.settings.AuditEntry;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.settings.internal.SettingRegistry.Definition;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Class: PlatformSettingService
 *
 * Implementación de {@link PlatformSettings}. Usa JDBC directo sobre el DataSource (las tablas son globales y sin RLS): no depende del contexto de tenant ni de Hibernate.
 *
 * La caché guarda un {@code Snapshot} con la versión global ({@code platform_setting_version}): al vencer su vigencia solo se vuelven a
 * leer los valores si la versión cambió, lo que permite que varias réplicas se enteren de un cambio hecho en otra. Un secreto que no se
 * puede descifrar con la clave maestra actual se ignora (se registra solo su nombre) y la vista lo muestra como definido, de modo que el
 * administrador sepa que debe volver a introducirlo.
 */
@Service
public class PlatformSettingService implements PlatformSettings {

    private static final Logger log = LoggerFactory.getLogger(PlatformSettingService.class);

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final SettingsCipher cipher;
    private final SettingsProperties props;
    private final Clock clock;

    private volatile Snapshot cached;
    private volatile Instant loadedAt = Instant.MIN;
    /** Claves secretas guardadas cuyo cifrado no se pudo abrir con la clave maestra actual (se omiten del snapshot). */
    private volatile Set<String> undecryptable = Set.of();

    @Autowired
    public PlatformSettingService(DataSource dataSource, SettingsCipher cipher, SettingsProperties props) {
        this(dataSource, cipher, props, Clock.systemUTC());
    }

    PlatformSettingService(DataSource dataSource, SettingsCipher cipher, SettingsProperties props, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.cipher = cipher;
        this.props = props;
        this.clock = clock;
    }

    @Override
    public Snapshot snapshot() {
        Snapshot c = cached;
        if (c != null && Duration.between(loadedAt, clock.instant()).compareTo(props.cacheTtl()) < 0) return c;
        return refresh(c);
    }

    @Override
    public Snapshot fresh() {
        return refresh(null);
    }

    /**
     * Function: refresh
     *
     * Relee la versión global; si coincide con la del snapshot conocido lo reutiliza, y si no, recarga y descifra todos los valores.
     */
    private synchronized Snapshot refresh(Snapshot known) {
        long version = jdbc.sql("select version from platform_setting_version where id = 1").query(Long.class).single();
        if (known != null && known.version() == version) {
            loadedAt = clock.instant();
            return known;
        }
        Map<String, String> values = new HashMap<>();
        Set<String> broken = new HashSet<>();
        for (Row r : jdbc.sql("select key, value_plain, value_cipher from platform_setting")
                .query((rs, i) -> new Row(rs.getString(1), rs.getString(2), rs.getBytes(3))).list()) {
            if (r.cipher() != null) {
                try {
                    values.put(r.key(), cipher.decrypt(r.key(), r.cipher()));
                } catch (RuntimeException e) {
                    // nunca se registra el mensaje ni valores: solo el nombre de la clave
                    broken.add(r.key());
                    log.warn("No se pudo descifrar el ajuste '{}': se ignora y aplica el entorno (reingrese el secreto en el portal)", r.key());
                }
            } else if (r.plain() != null) values.put(r.key(), r.plain());
        }
        Snapshot s = new Snapshot(version, Map.copyOf(values));
        undecryptable = Set.copyOf(broken);
        cached = s;
        loadedAt = clock.instant();
        return s;
    }

    private record Row(String key, String plain, byte[] cipher) { }

    @Override
    public List<SettingView> view(Collection<String> keys) {
        Snapshot s = fresh();
        Set<String> broken = undecryptable;
        List<SettingView> out = new ArrayList<>();
        for (String k : keys) {
            Definition d = SettingRegistry.require(k);
            String v = s.values().get(k);
            boolean set = v != null;
            if (d.secret() && !set && broken.contains(k)) {
                out.add(new SettingView(k, true, true, null, null));
                continue;
            }
            out.add(d.secret() ? new SettingView(k, true, set, null, set ? last4(v) : null) : new SettingView(k, false, set, v, null));
        }
        return out;
    }

    private static String last4(String v) {
        return v.length() <= 4 ? v : v.substring(v.length() - 4);
    }

    @Override
    public void validate(String key, String value) {
        Definition d = SettingRegistry.require(key);
        if (value == null || value.isBlank()) return;
        String error = d.validator().apply(value.trim());
        if (error != null) throw new DomainException(ErrorCode.VALIDATION, key + ": " + error);
    }

    @Override
    public void update(UUID actor, Map<String, String> values) {
        List<String> changed = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            for (Map.Entry<String, String> e : new TreeMap<>(values).entrySet()) {
                Definition d = SettingRegistry.require(e.getKey());
                if (e.getValue() == null) continue;
                String v = e.getValue().trim();
                if (v.isEmpty()) {
                    if (d.secret()) continue;
                    jdbc.sql("delete from platform_setting where key = :k").param("k", e.getKey()).update();
                    changed.add(e.getKey());
                    continue;
                }
                String error = d.validator().apply(v);
                if (error != null) throw new DomainException(ErrorCode.VALIDATION, e.getKey() + ": " + error);
                upsert(actor, d, v);
                changed.add(e.getKey());
            }
            if (changed.isEmpty()) return;
            bumpVersion();
            insertAudit(actor, "setting.update", null, "keys=" + String.join(",", changed));
        });
        if (!changed.isEmpty()) invalidate();
    }

    @Override
    public void clear(UUID actor, String key) {
        SettingRegistry.require(key);
        tx.executeWithoutResult(status -> {
            jdbc.sql("delete from platform_setting where key = :k").param("k", key).update();
            bumpVersion();
            insertAudit(actor, "setting.clear", key, null);
        });
        invalidate();
    }

    @Override
    public void recordAudit(UUID actor, String action, String key, String detail) {
        insertAudit(actor, action, key, detail);
    }

    @Override
    public List<AuditEntry> recentAudit(int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return jdbc.sql("""
                select a.id, a.at, a.actor, u.email, a.action, a.key, a.detail
                from platform_audit a left join platform_user u on u.id = a.actor
                order by a.at desc limit :n""").param("n", n)
                .query((rs, i) -> new AuditEntry(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(), rs.getObject(3, UUID.class),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7))).list();
    }

    private void upsert(UUID actor, Definition d, String value) {
        String plain = d.secret() ? null : value;
        byte[] blob = d.secret() ? cipher.encrypt(d.key(), value) : null;
        jdbc.sql("""
                insert into platform_setting(key, value_plain, value_cipher, version, updated_by, updated_at)
                values (:k, :p, :c, 1, :u, now())
                on conflict (key) do update set value_plain = excluded.value_plain, value_cipher = excluded.value_cipher,
                  version = platform_setting.version + 1, updated_by = excluded.updated_by, updated_at = now()""")
                .param("k", d.key()).param("p", plain).param("c", blob).param("u", actor).update();
    }

    private void bumpVersion() {
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();
    }

    private void insertAudit(UUID actor, String action, String key, String detail) {
        jdbc.sql("insert into platform_audit(id, actor, action, key, detail) values (:id, :a, :ac, :k, :d)")
                .param("id", UUID.randomUUID()).param("a", actor).param("ac", action).param("k", key).param("d", detail).update();
    }

    private void invalidate() {
        cached = null;
        loadedAt = Instant.MIN;
    }
}
