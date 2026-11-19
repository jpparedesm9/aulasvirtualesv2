package cloud.aulasvirtuales.lms.pagoplux;

import java.time.Instant;
import java.util.UUID;

/**
 * SPI de los propósitos de pago (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.6). {@code billing} y {@code membership} la
 * implementan; {@code pagoplux} la consume sin importarlos, así no hay ciclos entre módulos.
 */
public interface PaymentPurposeHandler {

    /** Si este consumidor atiende el propósito ({@code PLAN}, {@code PACK} o {@code MEMBERSHIP}). */
    boolean supports(String purpose);

    /**
     * La forma canónica de la referencia: la que se guarda en {@code payment_intent.purpose_ref}, la que cuenta en el tope por
     * {@code (propósito, referencia)} y la que recibe {@link #quote}. Pura y sin base de datos: dos grafías del mismo objeto (p. ej. un UUID
     * en mayúsculas o con grupos cortos) deben dar la misma cadena, o un anónimo esquivaría el tope con variantes. Una referencia que no se
     * puede canonicalizar lanza el mismo {@code DomainException} que daría {@link #quote} con ella (sin el valor en el mensaje). Por
     * omisión, sin espacios alrededor.
     */
    default String canonicalRef(String ref) { return ref == null ? null : ref.strip(); }

    /** Valida (409/404 con DomainException) y fija el importe. Sin efectos. */
    Quote quote(QuoteRequest request);

    /**
     * Asienta el pago y su efecto en una transacción propia de la implementación (la liquidación la llama fuera de toda transacción) y
     * devuelve {@code billing_payment.id}. Contrato (spec §4.5, Ruling 9):
     * <ul>
     *   <li><b>Idempotente por {@code (provider, externalRef)}</b>, garantizado por el índice único de la base
     *   ({@code billing_payment_provider_ref}), NO por consultar antes de insertar: dos llamadas pueden solaparse de verdad (el reintento
     *   retoma un pedido cuyo {@code fulfill} tarda más que {@code app.pagoplux.settling-retry-after}). La repetición devuelve el mismo pago
     *   sin repetir efectos.</li>
     *   <li><b>Conflicto de negocio permanente</b> (el efecto ya no se puede aplicar: p. ej. una suscripción PayPal aprobada o otro plan
     *   pagado entre la cotización y la liquidación, o un plan desconocido): lanzar un {@code DomainException} con estado HTTP 4xx, sin
     *   dejar NINGÚN efecto parcial (la transacción propia debe deshacerse). La liquidación deja el pedido en revisión con solo el código
     *   del error, cierra el aviso y no reintenta: el dinero está recibido y decide una persona desde la bandeja.</li>
     *   <li><b>Fallo transitorio</b> (base caída, un {@code DomainException} 5xx, cualquier otra excepción): lanzar otra cosa. El pedido
     *   queda en liquidación, el webhook responde 500 y la tarea programada reintenta.</li>
     * </ul>
     */
    UUID fulfill(PaidIntent paid);

    record QuoteRequest(UUID tenantId, UUID userId, String purpose, String ref) { }

    record Quote(int amountCents, String description) { }

    record PaidIntent(UUID intentId, UUID tenantId, UUID payerUserId, String purpose, String ref,
                      int amountCents, String transactionId, String voucher, Instant paidAt) { }
}
