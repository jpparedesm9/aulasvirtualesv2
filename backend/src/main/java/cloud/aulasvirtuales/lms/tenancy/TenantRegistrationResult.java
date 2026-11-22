package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

/**
 * Class: TenantRegistrationResult
 *
 * Resultado de registrar una institución.
 *
 * Parameters:
 *
 *    tenantId     - Institución creada.
 *    slug         - Identificador normalizado (minúsculas).
 *    loginUrl     - URL de ingreso (HTTPS, subdominio de la plataforma).
 *    customDomain - Instrucciones para verificar el dominio propio, o nulo si no se pidió.
 *    coupon       - Plan concedido por el cupón; nulo si no se envió código o no se pudo canjear (ADR-0102).
 */
public record TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain, RegistrationCoupons.Granted coupon) {
    public TenantRegistrationResult(UUID tenantId, String slug, String loginUrl, CustomDomainInstructions customDomain) {
        this(tenantId, slug, loginUrl, customDomain, null);
    }
    /**
     * Class: CustomDomainInstructions
     *
     * Registro TXT que la institución debe publicar para verificar su dominio propio.
     *
     * Parameters:
     *
     *    hostname       - Dominio propio solicitado.
     *    status         - Estado inicial ({@code PENDING}).
     *    txtRecordName  - Nombre completo del registro TXT.
     *    txtRecordValue - Valor que debe contener.
     */
    public record CustomDomainInstructions(String hostname, String status, String txtRecordName, String txtRecordValue) { }
}
