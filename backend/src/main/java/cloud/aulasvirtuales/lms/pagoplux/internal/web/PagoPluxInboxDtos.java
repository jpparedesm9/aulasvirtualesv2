package cloud.aulasvirtuales.lms.pagoplux.internal.web;

import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Event;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.OtherState;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Quarantined;
import cloud.aulasvirtuales.lms.pagoplux.internal.PagoPluxEventStore.Reason;
import cloud.aulasvirtuales.lms.pagoplux.internal.PaymentIntentStore.Intent;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Cuerpos de la bandeja de revisión de PagoPlux del portal (spec 2026-11-18 §8). Solo campos seguros: nunca el nombre ni la
 * identificación del pagador, ni sus hashes ({@code client_id_hash}, {@code payer_id_hash}), ni quién pagó ({@code payer_user_id}).
 */
public final class PagoPluxInboxDtos {
    private PagoPluxInboxDtos() { }

    /**
     * Avisos sin casar (uno registrado a mano se puede anular; uno real se vincula o se descarta), pedidos en revisión, pedidos atascados
     * ({@code CLAIMED} o {@code SETTLING} desde hace demasiado; un {@code CLAIMED} se puede enviar a revisión, un {@code SETTLING} es de
     * solo lectura) y avisos con un estado distinto de {@code PAGADO} más la cuarentena (los avisos guardados son de solo lectura; una fila de
     * cuarentena sin resolver se puede descartar con una nota y, si es {@code PAGADO}, registrar), cada lista acotada.
     */
    public record InboxView(List<UnmatchedEvent> events, List<ReviewIntent> intents, List<StuckIntent> stuck, List<OtherStateNotice> otherStates) { }

    /** De dónde sale una fila de {@link OtherStateNotice}: un aviso guardado o una fila de cuarentena. */
    public enum NoticeKind { EVENT, QUARANTINE }

    /**
     * Fila de «Avisos con otro estado»: un aviso guardado con {@code state} distinto de {@code PAGADO}
     * ({@link NoticeKind#EVENT}; solo lectura) o un aviso autenticado e ilegible en cuarentena ({@link NoticeKind#QUARANTINE}; si su
     * {@code state} es {@code PAGADO} y está sin resolver, la persona lo puede registrar con «Registrar aviso»; cualquiera sin resolver se
     * puede descartar con «Descartar fila» y una nota, que no se expone aquí). Los de cuarentena pueden
     * llegar sin {@code transactionId}, {@code state} ni {@code amountCents} (no se pudieron leer) y llevan {@code reason} (código fijo) y
     * {@code failingFields} (nombres de campo); los guardados, solo {@code intentStatus}, el estado del pedido con que se casaron, si lo hay.
     * {@code intentPaid}: ese pedido ya está {@code PAID} o {@code SETTLING}, es decir, hay dinero recibido y el procesador avisó otro
     * estado después (se resalta). Nunca el hash ni la identificación del pagador, ni el comprobante, ni texto libre.
     */
    public record OtherStateNotice(NoticeKind kind, UUID id, Instant receivedAt, String transactionId, String state, Integer amountCents, Reason reason,
                                   List<String> failingFields, String intentStatus, boolean intentPaid) {
        static OtherStateNotice of(OtherState e) {
            boolean paid = "PAID".equals(e.intentStatus()) || "SETTLING".equals(e.intentStatus());
            return new OtherStateNotice(NoticeKind.EVENT, e.id(), e.receivedAt(), e.transactionId(), e.state(), e.amountCents(), null, null, e.intentStatus(), paid);
        }

        static OtherStateNotice of(Quarantined q) {
            return new OtherStateNotice(NoticeKind.QUARANTINE, q.id(), q.receivedAt(), q.transactionId(), q.state(), q.amountCents(), q.reason(), q.failingFields(),
                    null, false);
        }
    }

    /**
     * Aviso pagado (u otro estado) sin pedido y sin cerrar. {@code note}: el desenlace anotado, si lo hay. {@code registered}: lo creó una
     * persona con «Registrar aviso» ({@link Event#registeredManually}) y sigue abierto: se puede «Anular registro» (y corregirlo registrando
     * de nuevo) pero no «Descartar»; la interfaz lo lee de aquí y no del prefijo de la nota. {@code candidates}: los pedidos con que se puede
     * vincular (mismo monto, abiertos, sin otra transacción, creados antes del pago y dentro de la ventana del casado), a lo sumo 20, el más
     * reciente primero.
     */
    public record UnmatchedEvent(UUID id, String transactionId, String state, int amountCents, String cardIssuer, String cardType, String tipoPago,
                                 String voucher, Instant paidAt, Instant receivedAt, String note, boolean registered, List<CandidateIntent> candidates) {
        static UnmatchedEvent of(Event e, List<CandidateIntent> candidates) {
            return new UnmatchedEvent(e.id(), e.transactionId(), e.state(), e.amountCents(), e.cardIssuer(), e.cardType(), e.tipoPago(), e.voucher(),
                    e.paidAt(), e.receivedAt(), e.note(), e.registeredManually(), candidates);
        }
    }

    /** Pedido con que se puede vincular un aviso sin casar. {@code tenantSlug} nulo si la institución ya no existe. Sin datos del pagador. */
    public record CandidateIntent(UUID id, UUID tenantId, String tenantSlug, String purpose, String purposeRef, int amountCents, String status,
                                  Instant createdAt) {
        static CandidateIntent of(Intent i, String tenantSlug) {
            return new CandidateIntent(i.id(), i.tenantId(), tenantSlug, i.purpose(), i.purposeRef(), i.amountCents(), i.status(), i.createdAt());
        }
    }

    /**
     * Pedido atascado: {@code CLAIMED} sin aviso o {@code SETTLING} sin terminar desde {@code since} (su reclamo o, sin reclamo, su
     * creación). {@code note}: el último error anotado (la clase de la excepción), si lo hay. Un {@code CLAIMED} se puede enviar a revisión
     * («Enviar a revisión»: pasa a {@code REVIEW} con una nota y deja de bloquear su referencia); un {@code SETTLING} es de solo lectura (la
     * tarea de reintento programada lo vuelve a intentar). Se resuelve contra el panel de PagoPlux o con las acciones de las otras listas.
     */
    public record StuckIntent(UUID id, UUID tenantId, String tenantSlug, String purpose, String purposeRef, int amountCents, String status,
                              String transactionId, String note, Instant createdAt, Instant since) {
        static StuckIntent of(Intent i, String tenantSlug) {
            return new StuckIntent(i.id(), i.tenantId(), tenantSlug, i.purpose(), i.purposeRef(), i.amountCents(), i.status(), i.transactionId(), i.note(),
                    i.createdAt(), i.claimedAt() != null ? i.claimedAt() : i.createdAt());
        }
    }

    /**
     * Pedido en {@code REVIEW}. {@code tenantSlug} nulo si la institución ya no existe. {@code note}: el motivo de la revisión (el código
     * del error del consumidor, un desajuste, {@code RELEASED} o, tras «Enviar a revisión», {@code REVISIÓN MANUAL: } seguido del texto
     * libre que escribió una persona de la plataforma, de hasta 500 caracteres); el sistema no le añade datos del pagador. Solo llega a
     * esta bandeja: la vista pública del estado del pedido no lleva {@code note}.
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

    /**
     * Cuerpo de «Descartar con nota» (un aviso) y de «Descartar fila» (una fila de cuarentena); la nota (1..500, sin caracteres de control)
     * la valida el controlador, antes de buscar nada.
     */
    public record DiscardBody(String note) { }

    /** Cuerpo de «Enviar a revisión»; la nota (1..500, sin caracteres de control) la valida el controlador. */
    public record ReviewBody(String note) { }

    /** Estado en que quedó el pedido tras vincular el aviso. */
    public record LinkResult(UUID intentId, UUID eventId, String status) { }

    /**
     * Cuerpo de «Registrar aviso»: lo que la persona lee en el panel de PagoPlux de una fila de cuarentena {@code PAGADO} (el id de la
     * transacción y el importe, que el aviso ilegible no pudo dar) y una nota. Los tres los valida el controlador (422 con la propiedad
     * {@code field}); un campo ausente llega nulo. El importe llega como {@link BigDecimal} y no como entero para que un decimal ({@code 12.9})
     * o un valor fuera del rango de un {@code int} ({@code 3000000000}) se rechacen con ese 422 en vez de truncarse o dar un 400 del framework.
     */
    public record RegisterBody(String transactionId, BigDecimal amountCents, String note) { }

    /** {@code eventId}: el aviso abierto y sin casar. {@code created}: falso si ya existía uno de esa transacción (no se duplica). */
    public record RegisterResult(UUID eventId, boolean created) { }
}
