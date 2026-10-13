package cloud.aulasvirtuales.lms.shared.backup;

import java.util.List;
import java.util.function.Function;

/**
 * Tabla de un módulo incluida en los respaldos del tenant.
 *
 * @param name              nombre de la tabla (tiene {@code tenant_id} y RLS)
 * @param orderBy           ORDER BY determinista del volcado (alias de la tabla: {@code t})
 * @param nodeColumns       columnas {@code bigint} que apuntan a {@code scope_node.id}; se reasignan al restaurar
 * @param storageKeyColumns columnas con una clave S3 del tenant ({@code t/<tenant>/...}); se revalidan y reescriben
 * @param scopeNode         true solo para {@code scope_node}: los ids son identidad global y los paths se recalculan
 * @param rowFilter         predicado SQL opcional (alias {@code t}) que limita las filas respaldadas, o null para todas. Es
 *                          constante del código (nunca entrada de usuario). Se aplica al volcado de la tabla y, en el caso de
 *                          {@code asset}, también a los archivos incluidos; la restauración sigue vaciando la tabla completa
 * @param credentialHashColumns columnas con un hash de credencial (contraseña, clave): al restaurar, un valor no nulo debe
 *                          ser un hash de coste acotado ({@code PasswordHasher.costWithinLimits}) o se rechaza el paquete
 * @param rowValidator      comprobación opcional de cada fila al restaurar, o null; si no la acepta se rechaza el paquete
 */
public record BackupTable(String name, String orderBy, List<String> nodeColumns, List<String> storageKeyColumns, boolean scopeNode,
                          String rowFilter, List<String> credentialHashColumns, RowValidator rowValidator) {

    /**
     * Valida una fila del paquete antes de insertarla. Recibe un lector de columnas de texto: devuelve el valor, o null si la
     * columna falta, es nula o no es una cadena JSON.
     */
    @FunctionalInterface
    public interface RowValidator {
        boolean accepts(Function<String, String> text);
    }

    public static BackupTable of(String name, String orderBy) {
        return new BackupTable(name, orderBy, List.of(), List.of(), false, null, List.of(), null);
    }

    public BackupTable withNodeColumns(String... columns) {
        return new BackupTable(name, orderBy, List.of(columns), storageKeyColumns, scopeNode, rowFilter, credentialHashColumns, rowValidator);
    }

    public BackupTable withStorageKeyColumns(String... columns) {
        return new BackupTable(name, orderBy, nodeColumns, List.of(columns), scopeNode, rowFilter, credentialHashColumns, rowValidator);
    }

    public BackupTable withRowFilter(String predicate) {
        return new BackupTable(name, orderBy, nodeColumns, storageKeyColumns, scopeNode, predicate, credentialHashColumns, rowValidator);
    }

    public BackupTable withCredentialHashColumns(String... columns) {
        return new BackupTable(name, orderBy, nodeColumns, storageKeyColumns, scopeNode, rowFilter, List.of(columns), rowValidator);
    }

    public BackupTable withRowValidator(RowValidator validator) {
        return new BackupTable(name, orderBy, nodeColumns, storageKeyColumns, scopeNode, rowFilter, credentialHashColumns, validator);
    }

    public static BackupTable scopeNodes() {
        return new BackupTable("scope_node", "nlevel(t.path), t.id", List.of(), List.of(), true, null, List.of(), null);
    }
}
