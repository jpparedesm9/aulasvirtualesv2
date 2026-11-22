package cloud.aulasvirtuales.lms.pagoplux;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Class: PayerData
 *
 * Payer billing data as validated by {@link PayerRules}. It is never persisted from this module, except the identification's HMAC. The
 * constraints are the same as those of the payment order body ({@code PagoPluxDtos.PayerBody}, with the caps of {@link PayerRules}):
 * whoever validates this data outside a payment request (the billing profiles) applies the same form.
 */
public record PayerData(@NotBlank @Size(max = PayerRules.IDENTIFICATION_MAX) String identification,
                        @NotBlank @Size(max = PayerRules.NAME_MAX) String name,
                        @NotBlank @Size(max = PayerRules.PHONE_MAX) String phone,
                        @NotBlank @Size(max = PayerRules.ADDRESS_MAX) String address,
                        @NotBlank @Email @Size(max = PayerRules.EMAIL_MAX) String email) { }
