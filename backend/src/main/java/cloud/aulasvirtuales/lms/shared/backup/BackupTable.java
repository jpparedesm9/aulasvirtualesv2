package cloud.aulasvirtuales.lms.shared.backup;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Class: BackupTable
 *
 * A module's table included in the tenant backups.
 *
 * Parameters:
 *
 *    name                  - Table name (it has {@code tenant_id} and RLS).
 *    orderBy               - Deterministic ORDER BY of the dump (table alias: {@code t}).
 *    nodeColumns           - {@code bigint} columns pointing to {@code scope_node.id}; reassigned on restore.
 *    storageKeyColumns     - Columns with an S3 key of the tenant ({@code t/<tenant>/...}); revalidated and rewritten.
 *    scopeNode             - True only for {@code scope_node}: the ids are global identity and the paths are recomputed.
 *    rowFilter             - Optional SQL predicate (alias {@code t}) that limits the rows backed up, or null for all. It is a code
 *                            constant (never user input). It applies to the dump of the table and, for {@code asset}, also to the
 *                            included files; the restore still empties the whole table.
 *    credentialHashColumns - Columns with a credential hash (password, key): on restore a non-null value must be a hash of bounded cost
 *                            ({@code PasswordHasher.costWithinLimits}) or the package is rejected.
 *    rowValidator          - Optional check of each row on restore, or null; if it does not accept it the package is rejected.
 *    rowRewriter           - Optional adaptation of each row on restore (after validating it), or null.
 */
public record BackupTable(String name, String orderBy, List<String> nodeColumns, List<String> storageKeyColumns, boolean scopeNode,
                          String rowFilter, List<String> credentialHashColumns, RowValidator rowValidator, RowRewriter rowRewriter) {

    /**
     * Validates a row of the package before inserting it. It receives a reader of text columns: it returns the value, or null if the
     * column is missing, null or not a JSON string.
     */
    @FunctionalInterface
    public interface RowValidator {
        boolean accepts(Function<String, String> text);
    }

    /**
     * Adapts a row written by an earlier version to the current schema. It receives the same reader as {@link RowValidator} and returns
     * the text columns to overwrite (a null value sets the column to NULL); an empty map leaves the row as it is.
     */
    @FunctionalInterface
    public interface RowRewriter {
        Map<String, String> rewrite(Function<String, String> text);
    }

    public static BackupTable of(String name, String orderBy) {
        return new BackupTable(name, orderBy, List.of(), List.of(), false, null, List.of(), null, null);
    }

    public BackupTable withNodeColumns(String... columns) {
        return new BackupTable(name, orderBy, List.of(columns), storageKeyColumns, scopeNode, rowFilter, credentialHashColumns, rowValidator,
                rowRewriter);
    }

    public BackupTable withStorageKeyColumns(String... columns) {
        return new BackupTable(name, orderBy, nodeColumns, List.of(columns), scopeNode, rowFilter, credentialHashColumns, rowValidator,
                rowRewriter);
    }

    public BackupTable withRowFilter(String predicate) {
        return new BackupTable(name, orderBy, nodeColumns, storageKeyColumns, scopeNode, predicate, credentialHashColumns, rowValidator,
                rowRewriter);
    }

    public BackupTable withCredentialHashColumns(String... columns) {
        return new BackupTable(name, orderBy, nodeColumns, storageKeyColumns, scopeNode, rowFilter, List.of(columns), rowValidator,
                rowRewriter);
    }

    public BackupTable withRowValidator(RowValidator validator) {
        return new BackupTable(name, orderBy, nodeColumns, storageKeyColumns, scopeNode, rowFilter, credentialHashColumns, validator,
                rowRewriter);
    }

    public BackupTable withRowRewriter(RowRewriter rewriter) {
        return new BackupTable(name, orderBy, nodeColumns, storageKeyColumns, scopeNode, rowFilter, credentialHashColumns, rowValidator,
                rewriter);
    }

    public static BackupTable scopeNodes() {
        return new BackupTable("scope_node", "nlevel(t.path), t.id", List.of(), List.of(), true, null, List.of(), null, null);
    }
}
