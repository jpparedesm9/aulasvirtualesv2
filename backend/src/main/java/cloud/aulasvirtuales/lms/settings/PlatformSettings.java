package cloud.aulasvirtuales.lms.settings;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Ajustes de plataforma editables en caliente (API del módulo `settings`). */
public interface PlatformSettings {

    /** Valores descifrados vigentes en BD (solo claves con valor) y la versión global con la que se leyeron. */
    record Snapshot(long version, Map<String, String> values) { }

    Snapshot snapshot();

    Snapshot fresh();

    List<SettingView> view(Collection<String> keys);

    /** Valida un valor propuesto contra el registro (en blanco = se ignora; clave desconocida o valor inválido = VALIDATION). */
    void validate(String key, String value);

    void update(UUID actor, Map<String, String> values);

    void clear(UUID actor, String key);

    void recordAudit(UUID actor, String action, String key, String detail);

    List<AuditEntry> recentAudit(int limit);
}
