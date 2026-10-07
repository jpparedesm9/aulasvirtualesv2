package cloud.aulasvirtuales.lms.shared.backup;

import java.util.List;

/**
 * Tabla de un módulo incluida en los respaldos del tenant.
 *
 * @param name              nombre de la tabla (tiene {@code tenant_id} y RLS)
 * @param orderBy           ORDER BY determinista del volcado (alias de la tabla: {@code t})
 * @param nodeColumns       columnas {@code bigint} que apuntan a {@code scope_node.id}; se reasignan al restaurar
 * @param storageKeyColumns columnas con una clave S3 del tenant ({@code t/<tenant>/...}); se revalidan y reescriben
 * @param scopeNode         true solo para {@code scope_node}: los ids son identidad global y los paths se recalculan
 */
public record BackupTable(String name, String orderBy, List<String> nodeColumns, List<String> storageKeyColumns, boolean scopeNode) {

    public static BackupTable of(String name, String orderBy) {
        return new BackupTable(name, orderBy, List.of(), List.of(), false);
    }

    public BackupTable withNodeColumns(String... columns) {
        return new BackupTable(name, orderBy, List.of(columns), storageKeyColumns, scopeNode);
    }

    public BackupTable withStorageKeyColumns(String... columns) {
        return new BackupTable(name, orderBy, nodeColumns, List.of(columns), scopeNode);
    }

    public static BackupTable scopeNodes() {
        return new BackupTable("scope_node", "nlevel(t.path), t.id", List.of(), List.of(), true);
    }
}
