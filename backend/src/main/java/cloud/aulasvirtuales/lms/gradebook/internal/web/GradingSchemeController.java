package cloud.aulasvirtuales.lms.gradebook.internal.web;

import cloud.aulasvirtuales.lms.gradebook.GradingScheme;
import cloud.aulasvirtuales.lms.gradebook.GradingScheme.Band;
import cloud.aulasvirtuales.lms.gradebook.internal.SchemeStore;
import cloud.aulasvirtuales.lms.gradebook.internal.SchemeValidator;
import cloud.aulasvirtuales.lms.gradebook.internal.Template;
import cloud.aulasvirtuales.lms.gradebook.internal.Template.Node;
import cloud.aulasvirtuales.lms.gradebook.internal.TemplateStore;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Esquema de calificación y plantilla de estructura de la institución (spec frente E §4 y §7). */
@RestController
@RequestMapping("/api/tenant/grading")
@PreAuthorize("@perm.has('tenant:settings:manage')")
public class GradingSchemeController {

    public record SchemeBody(Integer scale, BigDecimal passing, Boolean courseMayOverride, List<Band> bands) { }

    public record TemplateBody(Boolean editable, List<NodeBody> nodes) { }

    public record NodeBody(UUID id, String kind, String name, String method, BigDecimal weight, LocalDate startsOn, LocalDate endsOn,
                           List<NodeBody> children) {
        Node toNode() {
            return new Node(id, kind, name, method, weight, startsOn, endsOn, children == null ? null : children.stream().map(NodeBody::toNode).toList());
        }
    }

    private final SchemeStore schemes;
    private final TemplateStore templates;

    public GradingSchemeController(SchemeStore schemes, TemplateStore templates) {
        this.schemes = schemes;
        this.templates = templates;
    }

    @GetMapping("/scheme")
    public GradingScheme scheme() { return schemes.current(); }

    /** Reemplazo completo: lo que no se envía vuelve a su valor por defecto (las bandas, a ninguna). */
    @PutMapping("/scheme")
    public GradingScheme saveScheme(@RequestBody SchemeBody body) {
        GradingScheme scheme = SchemeValidator.validate(body.scale(), body.passing(), body.courseMayOverride(), body.bands());
        schemes.save(scheme);
        return scheme;
    }

    /** También con {@code period:manage}: el cierre de un bloque en todos los cursos de un periodo elige uno de sus bloques. */
    @GetMapping("/template")
    @PreAuthorize("@perm.has('tenant:settings:manage') or @perm.has('period:manage')")
    public Template template() { return templates.current(); }

    @PutMapping("/template")
    public Template saveTemplate(@RequestBody TemplateBody body) {
        List<Node> nodes = body.nodes() == null ? null : body.nodes().stream().map(n -> n == null ? null : n.toNode()).toList();
        return templates.save(body.editable() == null || body.editable(), nodes);
    }
}
