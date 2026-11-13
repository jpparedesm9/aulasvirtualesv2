package cloud.aulasvirtuales.lms.gradebook.internal;

import cloud.aulasvirtuales.lms.gradebook.internal.Template.Node;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Plantilla de estructura de la institución en contexto, sobre {@code gradebook_template} (una fila por institución, RLS forzada: cada
 * método es transaccional, que es la transacción que lleva app.tenant_id a la conexión).
 */
@Component("gradebookTemplateStore")
public class TemplateStore {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TemplateStore.class);

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public TemplateStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** La plantilla guardada, o la vacía y editable si la institución no guardó ninguna. */
    @Transactional(readOnly = true)
    public Template current() {
        return jdbc.query("SELECT editable, payload::text FROM gradebook_template WHERE tenant_id = ?",
                (rs, i) -> new Template(rs.getBoolean(1), read(rs.getString(2))), TenantContext.require())
                .stream().findFirst().orElse(Template.EMPTY);
    }

    /** Valida y reemplaza la plantilla; los nodos que ya existían conservan su id. Devuelve lo guardado. */
    @Transactional
    public Template save(boolean editable, List<Node> nodes) {
        Set<UUID> known = new HashSet<>();
        collect(current().nodes(), known);
        Template t = TemplateValidator.validate(editable, nodes, known);
        jdbc.update("""
                INSERT INTO gradebook_template (tenant_id, payload, editable, updated_at)
                VALUES (?, CAST(? AS jsonb), ?, now())
                ON CONFLICT (tenant_id)
                DO UPDATE SET payload = EXCLUDED.payload, editable = EXCLUDED.editable, updated_at = now()""",
                TenantContext.require(), json.writeValueAsString(t.nodes()), t.editable());
        return t;
    }

    private static void collect(List<Node> nodes, Set<UUID> into) {
        for (Node n : nodes) {
            into.add(n.id());
            collect(n.children(), into);
        }
    }

    private List<Node> read(String payload) {
        try {
            return json.readValue(payload, new TypeReference<List<Node>>() { });
        } catch (JacksonException e) {
            // Fallar y no devolver vacío: el siguiente guardado regeneraría todos los ids estables y rompería el cierre por periodo.
            log.error("Plantilla del calificador ilegible para la institución {}", TenantContext.require(), e);
            throw new IllegalStateException("gradebook_template.payload ilegible", e);
        }
    }
}
