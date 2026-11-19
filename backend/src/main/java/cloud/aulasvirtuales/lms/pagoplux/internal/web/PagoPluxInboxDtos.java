package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Cuerpos de la bandeja de revisión de PagoPlux del portal (spec 2026-11-18 §8). Solo campos seguros: nunca el nombre ni la
 * identificación del pagador, ni sus hashes ({@code client_id_hash}, {@code payer_id_hash}), ni quién pagó ({@code payer_user_id}).
 */
public final class PagoPluxInboxDtos {
    private PagoPluxInboxDtos() { }

    /** Avisos sin casar y pedidos en revisión, cada lista acotada. */
    public record InboxView(List<UnmatchedEvent> events, List<ReviewIntent> intents) { }

    /** Aviso pagado (u otro estado) sin pedido y sin cerrar. {@code note}: el desenlace anotado, si lo hay. */
    public record UnmatchedEvent(UUID id, String transactionId, String state, int amountCents, String cardIssuer, String cardType, String tipoPago,
                                 String voucher, Instant paidAt, Instant receivedAt, String note) {
        static UnmatchedEvent of(Event e) {
            return new UnmatchedEvent(e.id(), e.transactionId(), e.state(), e.amountCents(), e.cardIssuer(), e.cardType(), e.tipoPago(), e.voucher(),
                    e.paidAt(), e.receivedAt(), e.note());
        }
    }

    /**
     * Pedido en {@code REVIEW}. {@code tenantSlug} nulo si la institución ya no existe. {@code note}: el motivo de la revisión (el código
     * del error del consumidor, un desajuste o {@code RELEASED}); nunca lleva datos del pagador.
     */
    public record ReviewIntent(UUID id, UUID tenantId, String tenantSlug, String purpose, String purposeRef, int amountCents, String status,
                               String transactionId, String note, Instant createdAt) {
        static ReviewIntent of(Intent i, String tenantSlug) {
            return new ReviewIntent(i.id(), i.tenantId(), tenantSlug, i.purpose(), i.purposeRef(), i.amountCents(), i.status(), i.transactionId(), i.note(),
                    i.createdAt());
        }
    }

    /** Cuerpo de «Vincular a pedido». */
    public record LinkBody(@NotNull UUID intentId) { }

    /** Cuerpo de «Descartar con nota»; la nota (1..500, sin caracteres de control) la valida el controlador. */
    public record DiscardBody(String note) { }

    /** Estado en que quedó el pedido tras vincular el aviso. */
    public record LinkResult(UUID intentId, UUID eventId, String status) { }
}
