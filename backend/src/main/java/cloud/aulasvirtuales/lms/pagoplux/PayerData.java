package cloud.aulasvirtuales.lms.pagoplux;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Class: PayerData
 *
 * Datos de facturación del pagador tal como los valida {@link PayerRules}. Nunca se persisten desde este módulo, salvo el HMAC de la
 * identificación. Las restricciones son las mismas que las del cuerpo del pedido de pago ({@code PagoPluxDtos.PayerBody}, con los topes de
 * {@link PayerRules}): quien valida estos datos fuera de una petición de pago (los perfiles de facturación) aplica la misma forma.
 */
public record PayerData(@NotBlank @Size(max = PayerRules.IDENTIFICATION_MAX) String identification,
                        @NotBlank @Size(max = PayerRules.NAME_MAX) String name,
                        @NotBlank @Size(max = PayerRules.PHONE_MAX) String phone,
                        @NotBlank @Size(max = PayerRules.ADDRESS_MAX) String address,
                        @NotBlank @Email @Size(max = PayerRules.EMAIL_MAX) String email) { }
