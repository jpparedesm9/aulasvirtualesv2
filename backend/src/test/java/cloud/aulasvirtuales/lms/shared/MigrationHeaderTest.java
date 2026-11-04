package cloud.aulasvirtuales.lms.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Convención de migraciones desde V40: la primera línea declara la compatibilidad con el backend N-1.
 * El script de despliegue lee esa misma cabecera para decidir si basta el rollback de imagen o hace falta restaurar la base.
 */
class MigrationHeaderTest {

    private static final int MIN_VERSION = 40;

    @Test
    void v40WithoutHeaderIsReported() {
        var files = Map.of("V40__algo.sql", "CREATE TABLE x (id int);");
        assertThat(MigrationHeaders.violations(files, MIN_VERSION)).containsExactly("V40__algo.sql");
    }

    @Test
    void v40AdditiveIsAccepted() {
        var files = Map.of("V40__algo.sql", "-- compat: additive");
        assertThat(MigrationHeaders.violations(files, MIN_VERSION)).isEmpty();
    }

    @Test
    void v41BreakingIsAccepted() {
        var files = Map.of("V41__algo.sql", "-- compat: breaking");
        assertThat(MigrationHeaders.violations(files, MIN_VERSION)).isEmpty();
    }

    @Test
    void v39WithoutHeaderIsIgnored() {
        var files = Map.of("V39__algo.sql", "CREATE TABLE x (id int);");
        assertThat(MigrationHeaders.violations(files, MIN_VERSION)).isEmpty();
    }

    @Test
    void typoInHeaderIsReported() {
        var files = Map.of("V40__algo.sql", "-- compat: aditive");
        assertThat(MigrationHeaders.violations(files, MIN_VERSION)).containsExactly("V40__algo.sql");
    }

    @Test
    void everyMigrationFromV40CarriesACompatHeader() throws IOException {
        Map<String, String> firstLines = new LinkedHashMap<>();
        for (Resource resource : new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*.sql")) {
            firstLines.put(resource.getFilename(), firstLine(resource));
        }
        assertThat(firstLines).as("migraciones encontradas en classpath:db/migration").isNotEmpty();

        assertThat(MigrationHeaders.violations(firstLines, MIN_VERSION))
                .as("""
                        Desde V40 la PRIMERA línea de cada migración debe ser `-- compat: additive` o `-- compat: breaking`.
                        additive: el backend N-1 sigue arrancando y funcionando contra el esquema N (rollback de imagen basta).
                        breaking: el backend N-1 no arranca o falla contra el esquema N (el rollback exige restaurar la base).
                        Migraciones sin cabecera válida""")
                .isEmpty();
    }

    private static String firstLine(Resource resource) {
        try (InputStream in = resource.getInputStream()) {
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            int end = content.indexOf('\n');
            return (end < 0 ? content : content.substring(0, end)).stripTrailing();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
