package cloud.aulasvirtuales.lms.ai.internal.catalog;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.AiSlot;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Catálogo (ai_model) y asignaciones (ai_assignment). Tablas globales: JDBC directo, sin contexto de tenant.
 * Lectura cacheada 30 s por proceso; una mutación local invalida al instante; las de otra réplica se ven al vencer la caché.
 */
@Component
public class AiCatalog {

    /** Cadena = primario + hasta 4 respaldos en orden de prioridad. */
    public record Assignment(AiSlot slot, UUID primaryId, List<UUID> fallbackIds, double temperature, Integer maxTokens) { }

    public record ModelInput(AiProvider provider, AiModelSpec.Kind kind, String modelId, String label, BigDecimal priceIn, BigDecimal priceOut,
                             BigDecimal priceCached, int maxConcurrency, boolean supportsJson, Integer dimensions, Map<String, Object> extraParams,
                             boolean active, int sortOrder, String notes) { }

    private record State(List<AiModelSpec> models, Map<AiSlot, Assignment> assignments, Instant loadedAt, long generation) { }

    /** Longitud máxima de la cadena de una sección: primario + 4 respaldos. */
    public static final int MAX_CHAIN = 5;
    static final Duration TTL = Duration.ofSeconds(30);
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final AtomicLong generation = new AtomicLong();
    private final Object loadLock = new Object();
    private volatile State state;
    /** Solo para pruebas: se ejecuta tras leer las filas y antes de publicar el estado cacheado. */
    volatile Runnable afterQueryHook;

    @Autowired
    public AiCatalog(DataSource dataSource, ObjectMapper json) { this(dataSource, json, Clock.systemUTC()); }

    AiCatalog(DataSource dataSource, ObjectMapper json, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.json = json;
        this.clock = clock;
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    public List<AiModelSpec> models() { return current().models(); }

    public Optional<AiModelSpec> byId(UUID id) { return models().stream().filter(m -> m.id().equals(id)).findFirst(); }

    public Map<AiSlot, Assignment> assignments() { return current().assignments(); }

    /** Descarta la caché: el contador de generación invalida cualquier carga en curso que haya leído antes de este punto. */
    public void invalidate() {
        generation.incrementAndGet();
        state = null;
    }

    private boolean fresh(State s) {
        return s != null && s.generation() == generation.get() && Duration.between(s.loadedAt(), clock.instant()).compareTo(TTL) < 0;
    }

    private State current() {
        State s = state;
        return fresh(s) ? s : load();
    }

    private State load() {
        synchronized (loadLock) {
            State cached = state;
            if (fresh(cached)) return cached;   // otro hilo ya refrescó mientras esperábamos el candado
            long gen = generation.get();
            State loaded = query(gen);
            Runnable hook = afterQueryHook;
            if (hook != null) hook.run();
            if (generation.get() == gen) state = loaded;   // si hubo invalidate durante la lectura, no se cachea
            return loaded;
        }
    }

    private State query(long gen) {
        List<AiModelSpec> models = jdbc.sql("""
                SELECT id, provider, kind, model_id, label, price_in, price_out, price_cached, max_concurrency, supports_json, dimensions,
                       extra_params::text, active, sort_order, notes, last_test_ok, last_test_at, last_test_ms
                  FROM ai_model ORDER BY sort_order, label""").query(this::model).list();
        Map<AiSlot, Assignment> assignments = new EnumMap<>(AiSlot.class);
        Map<AiSlot, List<UUID>> chains = new EnumMap<>(AiSlot.class);
        jdbc.sql("SELECT slot, model_id FROM ai_assignment_model ORDER BY slot, position")
                .query((rs, i) -> Map.entry(AiSlot.valueOf(rs.getString(1)), rs.getObject(2, UUID.class))).list()
                .forEach(e -> chains.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).add(e.getValue()));
        jdbc.sql("SELECT slot, primary_model_id, temperature, max_tokens FROM ai_assignment")
                .query((rs, i) -> {
                    AiSlot slot = AiSlot.valueOf(rs.getString(1));
                    return new Assignment(slot, rs.getObject(2, UUID.class), List.copyOf(chains.getOrDefault(slot, List.of())),
                            rs.getBigDecimal(3).doubleValue(), rs.getObject(4, Integer.class));
                })
                .list().forEach(a -> assignments.put(a.slot(), a));
        return new State(List.copyOf(models), Map.copyOf(assignments), clock.instant(), gen);
    }

    private AiModelSpec model(ResultSet rs, int i) throws SQLException {
        String extra = rs.getString(12);
        Map<String, Object> params = extra == null ? Map.of() : json.readValue(extra, MAP);
        Timestamp at = rs.getTimestamp(17);
        return new AiModelSpec(rs.getObject(1, UUID.class), AiProvider.valueOf(rs.getString(2)), AiModelSpec.Kind.valueOf(rs.getString(3)),
                rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getInt(9), rs.getBoolean(10),
                rs.getObject(11, Integer.class), params, rs.getBoolean(13), rs.getInt(14), rs.getString(15), rs.getObject(16, Boolean.class),
                at == null ? null : at.toInstant(), rs.getObject(18, Integer.class));
    }

    // ---------------------------------------------------------------- mutaciones (portal)

    private static void requireSupported(ModelInput in) {
        if (in.provider() == AiProvider.ANTHROPIC && in.kind() == AiModelSpec.Kind.EMBEDDING) {
            throw new DomainException(ErrorCode.VALIDATION, "provider: Anthropic no ofrece embeddings");
        }
    }

    public UUID create(ModelInput in) {
        requireSupported(in);
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO ai_model (id, provider, kind, model_id, label, price_in, price_out, price_cached, max_concurrency, supports_json,
                                          dimensions, extra_params, active, sort_order, notes)
                    VALUES (:id, :provider, :kind, :model, :label, :pin, :pout, :pcached, :cap, :json, :dims, :extra::jsonb, :active, :sort, :notes)""")
                    .params(params(in)).param("id", id).update();
        } catch (DuplicateKeyException e) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        invalidate();
        return id;
    }

    public void update(UUID id, ModelInput in) {
        requireSupported(in);
        int n;
        try {
            n = jdbc.sql("""
                    UPDATE ai_model SET provider = :provider, kind = :kind, model_id = :model, label = :label, price_in = :pin, price_out = :pout,
                           price_cached = :pcached, max_concurrency = :cap, supports_json = :json, dimensions = :dims, extra_params = :extra::jsonb,
                           active = :active, sort_order = :sort, notes = :notes, updated_at = now()
                     WHERE id = :id""").params(params(in)).param("id", id).update();
        } catch (DuplicateKeyException e) {
            throw new DomainException(ErrorCode.CONFLICT);
        }
        if (n == 0) throw new DomainException(ErrorCode.NOT_FOUND);
        invalidate();
    }

    public void delete(UUID id) {
        if (jdbc.sql("DELETE FROM ai_model WHERE id = :id").param("id", id).update() == 0) throw new DomainException(ErrorCode.NOT_FOUND);
        invalidate();
    }

    public void recordTest(UUID id, boolean ok, int ms) {
        jdbc.sql("UPDATE ai_model SET last_test_ok = :ok, last_test_at = now(), last_test_ms = :ms WHERE id = :id")
                .param("ok", ok).param("ms", ms).param("id", id).update();
        invalidate();
    }

    public boolean isAssigned(UUID id) {
        return assignments().values().stream().anyMatch(a -> id.equals(a.primaryId()) || a.fallbackIds().contains(id));
    }

    /**
     * Valida tipo (CHAT para TEACHER/STUDENT, EMBEDDING para EMBEDDING), modelos activos, sin repetidos, cadena de a lo sumo
     * {@link #MAX_CHAIN} y que Embeddings no lleve respaldos; reemplaza primario y cadena en una sola transacción.
     */
    public void assign(AiSlot slot, UUID primaryId, List<UUID> fallbackIds, double temperature, Integer maxTokens) {
        List<UUID> fallbacks = fallbackIds == null ? List.of() : fallbackIds;
        AiModelSpec.Kind kind = slot.isChat() ? AiModelSpec.Kind.CHAT : AiModelSpec.Kind.EMBEDDING;
        invalidate();
        if (slot == AiSlot.EMBEDDING && !fallbacks.isEmpty()) {
            throw new DomainException(ErrorCode.VALIDATION, "fallbackModelIds: la sección Embeddings no admite respaldo (un índice usa un solo modelo)");
        }
        if (!fallbacks.isEmpty() && primaryId == null) {
            throw new DomainException(ErrorCode.VALIDATION, "fallbackModelIds: requiere un modelo primario");
        }
        if (fallbacks.size() + 1 > MAX_CHAIN) {
            throw new DomainException(ErrorCode.VALIDATION, "fallbackModelIds: la cadena admite como máximo " + MAX_CHAIN + " modelos (primario + " + (MAX_CHAIN - 1) + " respaldos)");
        }
        if (primaryId != null) requireUsable(primaryId, kind, "primaryModelId");
        HashSet<UUID> seen = new HashSet<>();
        if (primaryId != null) seen.add(primaryId);
        for (UUID f : fallbacks) {
            if (f == null) throw new DomainException(ErrorCode.VALIDATION, "fallbackModelIds: contiene un valor vacío");
            requireUsable(f, kind, "fallbackModelIds");
            if (!seen.add(f)) throw new DomainException(ErrorCode.VALIDATION, "fallbackModelIds: no puede repetir modelos ni incluir el primario");
        }
        if (temperature < 0 || temperature > 2) throw new DomainException(ErrorCode.VALIDATION, "temperature: debe estar entre 0 y 2");
        if (maxTokens != null && (maxTokens < 16 || maxTokens > 65_536)) {
            throw new DomainException(ErrorCode.VALIDATION, "maxTokens: debe estar entre 16 y 65536");
        }
        tx.executeWithoutResult(st -> {
            jdbc.sql("UPDATE ai_assignment SET primary_model_id = :p, temperature = :t, max_tokens = :m, updated_at = now() WHERE slot = :slot")
                    .param("p", primaryId).param("t", BigDecimal.valueOf(temperature)).param("m", maxTokens).param("slot", slot.name()).update();
            jdbc.sql("DELETE FROM ai_assignment_model WHERE slot = :slot").param("slot", slot.name()).update();
            for (int i = 0; i < fallbacks.size(); i++) {
                jdbc.sql("INSERT INTO ai_assignment_model (slot, position, model_id) VALUES (:slot, :pos, :model)")
                        .param("slot", slot.name()).param("pos", i + 1).param("model", fallbacks.get(i)).update();
            }
        });
        invalidate();
    }

    private void requireUsable(UUID id, AiModelSpec.Kind kind, String field) {
        AiModelSpec m = byId(id).orElseThrow(() -> new DomainException(ErrorCode.VALIDATION, field + ": el modelo no existe"));
        if (m.kind() != kind) throw new DomainException(ErrorCode.VALIDATION, field + ": el modelo es de tipo " + m.kind() + ", se esperaba " + kind);
        if (!m.active()) throw new DomainException(ErrorCode.VALIDATION, field + ": el modelo está inactivo (pruébalo y actívalo primero)");
    }

    private Map<String, Object> params(ModelInput in) {
        Map<String, Object> m = new HashMap<>();
        m.put("provider", in.provider().name());
        m.put("kind", in.kind().name());
        m.put("model", in.modelId().trim());
        m.put("label", in.label().trim());
        m.put("pin", in.priceIn());
        m.put("pout", in.priceOut());
        m.put("pcached", in.priceCached());
        m.put("cap", in.maxConcurrency());
        m.put("json", in.supportsJson());
        m.put("dims", in.dimensions());
        m.put("extra", in.extraParams() == null || in.extraParams().isEmpty() ? null : json.writeValueAsString(in.extraParams()));
        m.put("active", in.active());
        m.put("sort", in.sortOrder());
        m.put("notes", in.notes() == null || in.notes().isBlank() ? null : in.notes().trim());
        return m;
    }
}
