package cloud.aulasvirtuales.lms.settings;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Interface: PlatformSettings
 *
 * Ajustes de plataforma editables en caliente (API del módulo {@code settings}), globales y no por institución. Los secretos se guardan
 * cifrados con la clave maestra ({@code SETTINGS_MASTER_KEY}) y nunca salen en las vistas. Cada cambio sube un número de versión global
 * y deja una entrada de auditoría. Las lecturas pasan por una caché con vigencia corta; cuando la versión no cambia, se reutiliza.
 */
public interface PlatformSettings {

    /**
     * Class: Snapshot
     *
     * Valores descifrados vigentes en BD (solo claves con valor) y la versión global con la que se leyeron.
     *
     * Parameters:
     *
     *    version - Versión global de los ajustes al leerlos.
     *    values  - Clave a valor en claro; los secretos que no se pudieron descifrar no aparecen.
     */
    record Snapshot(long version, Map<String, String> values) { }

    /**
     * Function: snapshot
     *
     * Returns:
     *
     *    Los valores vigentes, de la caché si no ha vencido; al vencer consulta la versión y solo relee los valores si cambió.
     */
    Snapshot snapshot();

    /**
     * Function: fresh
     *
     * Returns:
     *
     *    Los valores vigentes sin esperar a que venza la caché (consulta la versión global en la base).
     */
    Snapshot fresh();

    /**
     * Function: view
     *
     * Parameters:
     *
     *    keys - Claves a mostrar; todas deben existir en el registro.
     *
     * Returns:
     *
     *    Una vista por clave: los secretos nunca llevan valor (solo si están definidos y sus 4 últimos caracteres).
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si alguna clave es desconocida.
     */
    List<SettingView> view(Collection<String> keys);

    /**
     * Function: validate
     *
     * Valida un valor propuesto contra el registro (en blanco = se ignora; clave desconocida o valor inválido = VALIDATION).
     *
     * Parameters:
     *
     *    key   - Clave del ajuste.
     *    value - Valor propuesto.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION}.
     */
    void validate(String key, String value);

    /**
     * Function: update
     *
     * Guarda varios ajustes en una transacción. Un valor null se ignora; en blanco, para un ajuste normal lo borra y para un secreto lo
     * deja como está (para borrar un secreto se usa {@link #clear}). Si algo cambió sube la versión global y registra una entrada de
     * auditoría con las claves, nunca los valores.
     *
     * Parameters:
     *
     *    actor  - Administrador de plataforma que hace el cambio.
     *    values - Clave a nuevo valor.
     *
     * Throws:
     *
     *    DomainException con {@code VALIDATION} si una clave es desconocida o un valor no es válido; no se guarda nada.
     */
    void update(UUID actor, Map<String, String> values);

    /**
     * Function: clear
     *
     * Borra un ajuste (también un secreto), sube la versión global y lo audita.
     *
     * Parameters:
     *
     *    actor - Administrador de plataforma.
     *    key   - Clave a borrar.
     */
    void clear(UUID actor, String key);

    /**
     * Function: recordAudit
     *
     * Añade una entrada a la auditoría de plataforma (p. ej. el resultado de una prueba de conexión).
     *
     * Parameters:
     *
     *    actor  - Administrador de plataforma.
     *    action - Acción registrada.
     *    key    - Clave afectada, o null.
     *    detail - Detalle sin datos sensibles, o null.
     */
    void recordAudit(UUID actor, String action, String key, String detail);

    /**
     * Function: recentAudit
     *
     * Parameters:
     *
     *    limit - Cuántas entradas; se acota entre 1 y 200.
     *
     * Returns:
     *
     *    Las entradas de auditoría más recientes primero.
     */
    List<AuditEntry> recentAudit(int limit);
}
