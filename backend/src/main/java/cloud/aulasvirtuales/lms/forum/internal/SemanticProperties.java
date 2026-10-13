package cloud.aulasvirtuales.lms.forum.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Búsqueda semántica del foro (spec §4, §6–§7). El trabajo de indexado respeta además {@code app.scheduling.enabled}.
 * {@code @DefaultValue} solo se aplica al enlazar (Binder), no con {@code new}.
 *
 * @param enabled             false = el trabajo no indexa nada (ni consulta el estado de la IA)
 * @param tick                intervalo entre pasadas del indexado
 * @param initialDelay        espera antes de la primera pasada tras el arranque
 * @param batchSize           mensajes por llamada a {@code embed} (1..256, el tope del gateway)
 * @param maxPerTenantPerTick mensajes embebidos como mucho por institución y pasada
 * @param maxCandidates       mensajes visibles más recientes del espacio que la búsqueda compara con la consulta. Por defecto
 *                            2 000 (no los 5 000 del primer diseño): sin índice vectorial el coste crece lineal con este tope;
 *                            con 1 024 dimensiones, ~0,3 s por búsqueda con 2 000 y ~0,65 s con 5 000
 *                            ({@code SemanticSearchPerformanceTest})
 * @param minSimilarity       parecido de coseno mínimo para devolver un mensaje (0..1)
 * @param limit               resultados de una búsqueda (1..50)
 * @param maxSearchesPerUserPerMinute búsquedas por significado que llegan al proveedor por persona y minuto (1..600); pasado el
 *                            tope, {@code UNAVAILABLE} sin llamar a la IA (el {@code embed} se paga y su cupo es global)
 */
@ConfigurationProperties("app.forum.semantic")
public record SemanticProperties(@DefaultValue("true") boolean enabled,
                                 @DefaultValue("PT2M") Duration tick,
                                 @DefaultValue("PT2M") Duration initialDelay,
                                 @DefaultValue("64") int batchSize,
                                 @DefaultValue("256") int maxPerTenantPerTick,
                                 @DefaultValue("2000") int maxCandidates,
                                 @DefaultValue("0.30") double minSimilarity,
                                 @DefaultValue("20") int limit,
                                 @DefaultValue("20") int maxSearchesPerUserPerMinute) {

    private static final String PREFIX = "app.forum.semantic.";

    public SemanticProperties {
        requirePositive("tick", tick);
        requirePositive("initial-delay", initialDelay);
        requireRange("batch-size", batchSize, 1, 256);
        requireRange("max-per-tenant-per-tick", maxPerTenantPerTick, 1, Integer.MAX_VALUE);
        requireRange("max-candidates", maxCandidates, 1, Integer.MAX_VALUE);
        if (!(minSimilarity >= 0 && minSimilarity <= 1)) {   // también rechaza NaN
            throw new IllegalArgumentException(PREFIX + "min-similarity debe estar entre 0 y 1");
        }
        requireRange("limit", limit, 1, 50);
        requireRange("max-searches-per-user-per-minute", maxSearchesPerUserPerMinute, 1, 600);
    }

    private static void requirePositive(String name, Duration value) {
        if (value == null || value.compareTo(Duration.ZERO) <= 0) throw new IllegalArgumentException(PREFIX + name + " debe ser mayor que cero");
    }

    private static void requireRange(String name, int value, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(PREFIX + name + (max == Integer.MAX_VALUE ? " debe ser al menos " + min
                    : " debe estar entre " + min + " y " + max));
        }
    }
}
