package cloud.aulasvirtuales.lms.shared;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Verifica la cabecera {@code -- compat:} que toda migración Flyway debe llevar como primera línea desde cierta versión. */
final class MigrationHeaders {

    private static final Pattern VERSION = Pattern.compile("^V(\\d+)__.*");
    private static final Set<String> VALID = Set.of("-- compat: additive", "-- compat: breaking");

    private MigrationHeaders() { }

    /**
     * @param firstLineByFileName primera línea de cada migración, indexada por nombre de archivo ({@code V40__algo.sql})
     * @param minVersion primera versión que exige cabecera
     * @return nombres de migración con versión &ge; {@code minVersion} cuya primera línea no es una cabecera válida, ordenados por nombre
     */
    static List<String> violations(Map<String, String> firstLineByFileName, int minVersion) {
        return firstLineByFileName.entrySet().stream()
                .filter(e -> versionOf(e.getKey()) >= minVersion)
                .filter(e -> e.getValue() == null || !VALID.contains(e.getValue().strip()))
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
    }

    private static long versionOf(String fileName) {
        Matcher m = VERSION.matcher(fileName);
        return m.matches() ? Long.parseLong(m.group(1)) : -1;
    }
}
