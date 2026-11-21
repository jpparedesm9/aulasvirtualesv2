package cloud.aulasvirtuales.lms.billing.internal.web;

import cloud.aulasvirtuales.lms.billing.internal.BillingProfileService.ProfileData;

/**
 * Cuerpos de la API de perfiles de facturación. Sin anotaciones de validación a propósito: los topes, el saneado y la identificación los
 * valida {@code BillingProfileService} con las reglas del pago, y así todo rechazo lleva {@code field = payer.<campo>} (o {@code scope},
 * {@code label}, {@code consent}), nunca el valor. Las respuestas son los registros del servicio ({@code Listing} y {@code Profile}).
 */
public final class BillingProfileDtos {
    private BillingProfileDtos() { }

    /** POST: {@code scope} es {@code INSTITUTION} o {@code PERSONAL}; {@code consent} tiene que ser {@code true}. */
    public record CreateBody(String scope, String label, String idType, String identification, String name, String address, String phone,
                             String email, Boolean isDefault, Boolean consent) {
        ProfileData data() { return new ProfileData(idType, identification, name, address, phone, email); }
    }

    /** PUT: igual que el alta sin {@code scope} (el ámbito de un perfil no cambia) ni {@code consent} (se conserva el original). */
    public record UpdateBody(String label, String idType, String identification, String name, String address, String phone, String email,
                             Boolean isDefault) {
        ProfileData data() { return new ProfileData(idType, identification, name, address, phone, email); }
    }
}
