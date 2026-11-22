package cloud.aulasvirtuales.lms.pagoplux;

import java.time.Instant;
import java.util.UUID;

/**
 * Interface: PaymentPurposeHandler
 *
 * SPI de los propósitos de pago (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.6). {@code billing} y {@code membership} la
 * implementan; {@code pagoplux} la consume sin importarlos, así no hay ciclos entre módulos.
 */
public interface PaymentPurposeHandler {

    /**
     * Function: supports
     *
     * Si este consumidor atiende el propósito ({@code PLAN}, {@code PACK} o {@code MEMBERSHIP}).
     *
     * Parameters:
     *
     *    purpose - Propósito del pedido de pago.
     *
     * Returns:
     *
     *    Verdadero si esta implementación lo atiende.
     */
    boolean supports(String purpose);

    /**
     * Function: canonicalRef
     *
     * La forma canónica de la referencia: la que se guarda en {@code payment_intent.purpose_ref}, la que cuenta en el tope por
     * {@code (propósito, referencia)} y la que recibe {@link #quote}. Pura y sin base de datos: dos grafías del mismo objeto (p. ej. un UUID
     * en mayúsculas o con grupos cortos) deben dar la misma cadena, o un anónimo esquivaría el tope con variantes. Por omisión, sin
     * espacios alrededor.
     *
     * Parameters:
     *
     *    ref - Referencia tal como llegó.
     *
     * Returns:
     *
     *    La referencia canónica ({@code null} si llegó {@code null} en la implementación por omisión).
     *
     * Throws:
     *
     *    DomainException - Si la referencia no se puede canonicalizar: el mismo que daría {@link #quote} con ella (sin el valor en el
     *    mensaje).
     */
    default String canonicalRef(String ref) { return ref == null ? null : ref.strip(); }

    /**
     * Function: quote
     *
     * Valida y fija el importe. Sin efectos.
     *
     * Parameters:
     *
     *    request - Institución, usuario, propósito y referencia canónica.
     *
     * Returns:
     *
     *    El importe en centavos y la descripción.
     *
     * Throws:
     *
     *    DomainException - 409 o 404 cuando el objeto no se puede cobrar.
     */
    Quote quote(QuoteRequest request);

    /**
     * Function: fulfill
     *
     * Asienta el pago y su efecto en una transacción propia de la implementación (la liquidación la llama fuera de toda transacción) y
     * devuelve {@code billing_payment.id}. Contrato (spec §4.5, Ruling 9):
     *
     * - *Idempotente por {@code (provider, externalRef)}*, garantizado por el índice único de la base
     *   ({@code billing_payment_provider_ref}), NO por consultar antes de insertar: dos llamadas pueden solaparse de verdad (el reintento
     *   retoma un pedido cuyo {@code fulfill} tarda más que {@code app.pagoplux.settling-retry-after}). La repetición devuelve el mismo pago
     *   sin repetir efectos.
     * - *Conflicto de negocio permanente* (el efecto ya no se puede aplicar: p. ej. una suscripción PayPal aprobada o otro plan
     *   pagado entre la cotización y la liquidación, o un plan desconocido): lanzar un {@code DomainException} con estado HTTP 4xx, sin
     *   dejar NINGÚN efecto parcial (la transacción propia debe deshacerse). La liquidación deja el pedido en revisión con solo el código
     *   del error, cierra el aviso y no reintenta: el dinero está recibido y decide una persona desde la bandeja.
     * - *Fallo transitorio* (base caída, un {@code DomainException} 5xx, cualquier otra excepción): lanzar otra cosa. El pedido
     *   queda en liquidación, el webhook responde 500 y la tarea programada reintenta.
     *
     * Parameters:
     *
     *    paid - El pedido cobrado y los datos de la transacción.
     *
     * Returns:
     *
     *    El id de {@code billing_payment}.
     */
    UUID fulfill(PaidIntent paid);

    /**
     * Class: QuoteRequest
     *
     * Lo que se cotiza: institución, usuario, propósito y referencia canónica.
     */
    record QuoteRequest(UUID tenantId, UUID userId, String purpose, String ref) { }

    /**
     * Class: Quote
     *
     * Importe en centavos y descripción que devuelve {@link #quote}.
     */
    record Quote(int amountCents, String description) { }

    /**
     * Class: PaidIntent
     *
     * Pedido ya cobrado que recibe {@link #fulfill}: identificadores, importe, id de transacción y comprobante de PagoPlux, y fecha de pago.
     */
    record PaidIntent(UUID intentId, UUID tenantId, UUID payerUserId, String purpose, String ref,
                      int amountCents, String transactionId, String voucher, Instant paidAt) { }
}
