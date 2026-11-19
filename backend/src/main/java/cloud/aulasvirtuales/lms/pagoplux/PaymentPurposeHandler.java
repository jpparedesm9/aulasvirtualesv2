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

    /** Valida (409/404 con DomainException) y fija el importe. Sin efectos. */
    Quote quote(QuoteRequest request);

    /** Idempotente por (provider, externalRef). Cada implementación abre su propia transacción. Devuelve billing_payment.id. */
    UUID fulfill(PaidIntent paid);

    record QuoteRequest(UUID tenantId, UUID userId, String purpose, String ref) { }

    record Quote(int amountCents, String description) { }

    record PaidIntent(UUID intentId, UUID tenantId, UUID payerUserId, String purpose, String ref,
                      int amountCents, String transactionId, String voucher, Instant paidAt) { }
}
