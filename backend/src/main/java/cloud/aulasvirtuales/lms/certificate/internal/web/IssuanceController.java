package cloud.aulasvirtuales.lms.certificate.internal.web;

import cloud.aulasvirtuales.lms.certificate.internal.IssuanceService;
import cloud.aulasvirtuales.lms.certificate.internal.IssuanceService.OrderView;
import cloud.aulasvirtuales.lms.certificate.internal.IssuedRef;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Emitir a mano, regenerar y órdenes en bloque desde la gestión del curso ({@code certificate:issue}); revocar desde la administración
 * ({@code certificate:manage}). Las reglas, el orden de los errores y la validación viven en {@link IssuanceService}.
 */
@RestController
@RequestMapping("/api/tenant")
@PreAuthorize("hasRole('USER')")
public class IssuanceController {

    private final IssuanceService issuance;

    /** {@code type}: {@code PARTICIPATION} o {@code APPROVAL}; {@code note}: nota interna opcional (hasta 500 caracteres). */
    public record IssueBody(UUID userId, String type, String note) { }

    /** {@code reason}: de 1 a 500 caracteres. */
    public record RevokeBody(String reason) { }

    /**
     * {@code kind}: {@code ISSUE_QUALIFIED} o {@code REGENERATE}; {@code type}: {@code PARTICIPATION}, {@code APPROVAL} o nulo (los dos);
     * {@code userIds}: nulo = todo el curso, o hasta 500.
     */
    public record OrderBody(String kind, String type, List<UUID> userIds) { }

    public record OrderCreated(UUID orderId) { }

    public IssuanceController(IssuanceService issuance) { this.issuance = issuance; }

    @PostMapping("/courses/{courseId}/certificate/issue")
    @ResponseStatus(HttpStatus.CREATED)
    public IssuedRef issue(@PathVariable UUID courseId, @RequestBody IssueBody body) {
        return issuance.issueByHand(courseId, body.userId(), body.type(), body.note());
    }

    @PostMapping("/courses/{courseId}/certificate/certificates/{id}/regenerate")
    public IssuedRef regenerate(@PathVariable UUID courseId, @PathVariable UUID id) {
        return issuance.regenerateByHand(courseId, id);
    }

    /** Orden en bloque; la procesa el trabajo periódico y su avance se consulta con {@link #order}. */
    @PostMapping("/courses/{courseId}/certificate/orders")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public OrderCreated createOrder(@PathVariable UUID courseId, @RequestBody OrderBody body) {
        return new OrderCreated(issuance.createOrder(courseId, body.kind(), body.type(), body.userIds()));
    }

    @GetMapping("/courses/{courseId}/certificate/orders/{id}")
    public OrderView order(@PathVariable UUID courseId, @PathVariable UUID id) {
        return issuance.order(courseId, id);
    }

    @PostMapping("/certificates/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable UUID id, @RequestBody RevokeBody body) {
        issuance.revokeByHand(id, body.reason());
    }
}
