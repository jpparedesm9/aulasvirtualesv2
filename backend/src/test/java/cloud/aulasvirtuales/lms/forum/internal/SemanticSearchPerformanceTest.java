package cloud.aulasvirtuales.lms.forum.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Coste de la consulta semántica sin índice vectorial (spec §9, riesgo 1; ruling R2): un espacio sintético de 5 000 mensajes con
 * vectores de 1 024 dimensiones. Mide la consulta real de {@link EmbeddingStore#similar} (caché caliente) con el tope de
 * candidatos por defecto y con 5 000, sin y con la restricción de «responde primero», y con 4 búsquedas a la vez. Imprime las
 * cifras (líneas {@code SEMANTIC-PERF}) y solo afirma una cota generosa para el contenedor de pruebas: la cifra se anota en el
 * informe y en el ADR, no se oculta en una aserción.
 */
class SemanticSearchPerformanceTest extends AbstractIntegrationTest {

    static final int POSTS = 5_000;
    static final int DIMS = 1_024;
    /** Cota del p95 con el tope por defecto, holgada frente a lo medido (~250–450 ms) para no fallar en un CI lento. */
    static final long BOUND_MS = 1_500;

    @Autowired EmbeddingStore store;
    @Autowired SemanticProperties props;
    @Autowired PlatformTransactionManager txManager;
    @Autowired Environment env;

    SingleConnectionDataSource ds;
    JdbcTemplate su;
    UUID tenant;
    UUID space;
    UUID newest;
    float[] query;
    double queryNorm;

    @BeforeEach
    void seed() {
        ds = new SingleConnectionDataSource(env.getRequiredProperty("spring.flyway.url"),
                env.getRequiredProperty("spring.flyway.user"), env.getRequiredProperty("spring.flyway.password"), true);
        su = new JdbcTemplate(ds);
        tenant = UUID.randomUUID();
        su.update("INSERT INTO tenant(id, slug, name, status) VALUES (?, ?, 'Rendimiento', 'ACTIVE')", tenant, "sperf" + tenant.toString().substring(0, 8));
        UUID course = UUID.randomUUID();
        Long node = su.queryForObject("INSERT INTO scope_node(tenant_id, level, path) VALUES (?, 10, 'c'::ltree) RETURNING id", Long.class, tenant);
        su.update("INSERT INTO course(id, tenant_id, node_id, short_name, full_name) VALUES (?, ?, ?, 'P', 'P')", course, tenant, node);
        space = UUID.randomUUID();
        su.update("INSERT INTO forum_space(id, tenant_id, course_id, kind) VALUES (?, ?, ?, 'WALL')", space, tenant, course);
        su.update("""
                INSERT INTO forum_topic(id, tenant_id, space_id, category, title)
                SELECT gen_random_uuid(), ?, ?, 'GENERAL', 'Tema ' || g FROM generate_series(1, ?) g""", tenant, space, POSTS / 10);
        su.update("""
                INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, body, created_at)
                SELECT gen_random_uuid(), t.tenant_id, t.id, NULL, 0, 'Raiz', now() - make_interval(secs => random() * 1e6)
                  FROM forum_topic t WHERE t.space_id = ?""", space);
        su.update("""
                INSERT INTO forum_post(id, tenant_id, topic_id, parent_id, depth, body, created_at)
                SELECT gen_random_uuid(), r.tenant_id, r.topic_id, r.id, 1, 'Respuesta ' || g,
                       now() - make_interval(secs => random() * 1e6)
                  FROM forum_post r JOIN forum_topic t ON t.id = r.topic_id, generate_series(1, 9) g WHERE t.space_id = ?""", space);
        su.update("""
                INSERT INTO forum_post_embedding(post_id, tenant_id, space_id, model_id, dimensions, vector, norm, text_hash)
                SELECT p.id, p.tenant_id, ?, 'modelo-perf', ?, v.vec, (SELECT sqrt(sum(x::float8 * x::float8)) FROM unnest(v.vec) x), '\\x00'
                  FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id
                 CROSS JOIN LATERAL (SELECT array_agg((random() - 0.5)::real) AS vec FROM generate_series(1, ?) WHERE p.id IS NOT NULL) v
                 WHERE t.space_id = ?""", space, DIMS, DIMS, space);
        su.execute("ANALYZE forum_post_embedding");
        su.execute("ANALYZE forum_post");
        newest = su.queryForObject("""
                SELECT p.id FROM forum_post p JOIN forum_topic t ON t.id = p.topic_id WHERE t.space_id = ?
                 ORDER BY p.created_at DESC, p.id DESC LIMIT 1""", UUID.class, space);
        Float[] boxed = (Float[]) su.queryForObject("SELECT vector FROM forum_post_embedding WHERE post_id = ?",
                (rs, n) -> rs.getArray(1).getArray(), newest);
        query = new float[DIMS];
        double sum = 0;
        for (int i = 0; i < DIMS; i++) {
            query[i] = boxed[i];
            sum += (double) query[i] * query[i];
        }
        queryNorm = Math.sqrt(sum);
    }

    @AfterEach
    void cleanUp() {
        su.update("DELETE FROM tenant WHERE id = ?", tenant);
        ds.destroy();
    }

    List<EmbeddingStore.Similar> search(RespondFirstFilter.Scope scope, int candidates) {
        TransactionTemplate read = new TransactionTemplate(txManager);
        read.setReadOnly(true);
        return TenantContext.runAs(tenant, () -> read.execute(st ->
                store.similar(space, scope, "modelo-perf", query, queryNorm, candidates, props.minSimilarity(), props.limit())));
    }

    /** Milisegundos de cada una de {@code runs} búsquedas tras 3 de calentamiento, ordenados. */
    long[] measure(RespondFirstFilter.Scope scope, int candidates, int runs) {
        for (int i = 0; i < 3; i++) search(scope, candidates);
        long[] ms = new long[runs];
        for (int i = 0; i < runs; i++) {
            long t = System.nanoTime();
            search(scope, candidates);
            ms[i] = (System.nanoTime() - t) / 1_000_000;
        }
        Arrays.sort(ms);
        return ms;
    }

    static String literal(float[] v) {
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i < v.length; i++) b.append(i > 0 ? "," : "").append(v[i]);
        return b.append('}').toString();
    }

    static long p95(long[] sorted) { return sorted[(int) Math.ceil(sorted.length * 0.95) - 1]; }

    static void print(String label, long[] ms) {
        System.out.printf("SEMANTIC-PERF %-40s n=%d min=%d mediana=%d p95=%d max=%d ms%n", label, ms.length, ms[0], ms[ms.length / 2],
                p95(ms), ms[ms.length - 1]);
    }

    @Test
    void searchOverFiveThousandVectorsOfOneThousandDimensions() throws Exception {
        RespondFirstFilter.Scope open = RespondFirstFilter.Scope.unrestricted(UUID.randomUUID());
        int cap = props.maxCandidates();

        List<EmbeddingStore.Similar> hits = search(open, cap);
        assertThat(hits).isNotEmpty();
        assertThat(hits.getFirst().postId()).as("el vector idéntico a la consulta va primero").isEqualTo(newest);
        assertThat(hits.getFirst().score()).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-5));
        // el producto escalar en línea (EmbeddingStore.DOT) es el mismo que forum_dot de V22
        Double viaFunction = su.queryForObject("SELECT forum_dot(vector, ?::real[]) / (norm * ?) FROM forum_post_embedding WHERE post_id = ?",
                Double.class, literal(query), queryNorm, newest);
        assertThat(hits.getFirst().score()).isCloseTo(viaFunction, org.assertj.core.data.Offset.offset(1e-9));

        long[] byDefault = measure(open, cap, 20);
        print("tope por defecto (" + cap + ")", byDefault);
        print("5000 candidatos", measure(open, POSTS, 10));
        print("tope por defecto, responde primero (sin nada visible)", measure(new RespondFirstFilter.Scope(UUID.randomUUID(), true), cap, 10));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Long>> fs = new ArrayList<>();
            long t0 = System.nanoTime();
            for (int i = 0; i < 16; i++) {
                fs.add(pool.submit(() -> {
                    long t = System.nanoTime();
                    search(open, cap);
                    return (System.nanoTime() - t) / 1_000_000;
                }));
            }
            long[] ms = new long[fs.size()];
            for (int i = 0; i < ms.length; i++) ms[i] = fs.get(i).get();
            Arrays.sort(ms);
            print("4 a la vez, tope por defecto", ms);
            System.out.printf("SEMANTIC-PERF 16 búsquedas con 4 hilos en %d ms%n", (System.nanoTime() - t0) / 1_000_000);
        } finally {
            pool.shutdown();
        }

        assertThat(p95(byDefault)).as("p95 con el tope por defecto (ms)").isLessThan(BOUND_MS);
    }
}
