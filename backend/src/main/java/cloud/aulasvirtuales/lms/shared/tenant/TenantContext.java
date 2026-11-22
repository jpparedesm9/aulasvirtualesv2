package cloud.aulasvirtuales.lms.shared.tenant;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Class: TenantContext
 *
 * Institución activa del hilo actual (ThreadLocal). La fijan el filtro de resolución de institución o los llamadores que actúan en nombre de
 * una (tareas programadas, eventos) y la consume la capa de persistencia multi-institución, de modo que cada consulta se ejecuta con el
 * aislamiento de la institución vigente. Sin valor significa "plataforma": ver {@link #isPlatform()}.
 *
 * Al ser un ThreadLocal no se propaga a otros hilos: quien lance trabajo asíncrono debe volver a fijarla con {@link #runAs(UUID, Runnable)}.
 */
public final class TenantContext {

    /**
     * Constant: PLATFORM
     *
     * Identificador reservado (UUID cero) para el ámbito de plataforma, es decir, sin institución concreta.
     */
    public static final UUID PLATFORM = new UUID(0L, 0L);
    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private TenantContext() { }

    /**
     * Function: current
     *
     * Returns:
     *
     *    La institución activa, o vacío si el hilo no tiene ninguna.
     */
    public static Optional<UUID> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    /**
     * Function: currentOrPlatform
     *
     * Returns:
     *
     *    La institución activa o, si no hay ninguna, {@link #PLATFORM}.
     */
    public static UUID currentOrPlatform() {
        return current().orElse(PLATFORM);
    }

    /**
     * Function: require
     *
     * Exige que haya una institución activa.
     *
     * Returns:
     *
     *    La institución activa.
     *
     * Throws:
     *
     *    DomainException con {@code TENANT_REQUIRED} (400) si no hay ninguna.
     */
    public static UUID require() {
        return current().orElseThrow(() -> new DomainException(ErrorCode.TENANT_REQUIRED));
    }

    /**
     * Function: isPlatform
     *
     * Returns:
     *
     *    true si no hay institución activa o la activa es {@link #PLATFORM}.
     */
    public static boolean isPlatform() {
        return current().isEmpty() || PLATFORM.equals(CURRENT.get());
    }

    /**
     * Function: set
     *
     * Fija la institución del hilo. Quien la fija en un hilo reutilizable (pool, servlet) debe limpiarla al terminar con {@link #clear()}.
     *
     * Parameters:
     *
     *    tenantId - Institución a fijar; null equivale a {@link #clear()}.
     */
    public static void set(UUID tenantId) {
        if (tenantId == null) CURRENT.remove(); else CURRENT.set(tenantId);
    }

    /**
     * Function: clear
     *
     * Quita la institución del hilo actual.
     */
    public static void clear() {
        CURRENT.remove();
    }

    /**
     * Function: runAs
     *
     * Ejecuta la acción con otra institución y restaura la anterior (aunque la acción lance una excepción).
     *
     * Parameters:
     *
     *    tenantId - Institución con la que corre la acción; null limpia el contexto durante la acción.
     *    action   - Trabajo a ejecutar.
     *
     * Returns:
     *
     *    Lo que devuelva la acción.
     */
    public static <T> T runAs(UUID tenantId, Supplier<T> action) {
        UUID previous = CURRENT.get();
        set(tenantId);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    /**
     * Function: runAs
     *
     * Variante de {@link #runAs(UUID, Supplier)} para una acción sin resultado.
     *
     * Parameters:
     *
     *    tenantId - Institución con la que corre la acción.
     *    action   - Trabajo a ejecutar.
     */
    public static void runAs(UUID tenantId, Runnable action) {
        runAs(tenantId, () -> { action.run(); return null; });
    }
}
