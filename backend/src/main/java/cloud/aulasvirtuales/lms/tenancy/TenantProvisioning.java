package cloud.aulasvirtuales.lms.tenancy;

/**
 * Interface: TenantProvisioning
 *
 * API pública del alta de instituciones.
 */
public interface TenantProvisioning {

    /**
     * Function: register
     *
     * Crea una institución completa con su administrador y la deja ACTIVE.
     *
     * Parameters:
     *
     *    registration - Datos del registro.
     *
     * Returns:
     *
     *    El identificador, la URL de ingreso y, si pidió dominio propio, las instrucciones DNS para verificarlo.
     *
     * Throws:
     *
     *    DomainException con {@code SLUG_INVALID}, {@code SLUG_TAKEN}, {@code DOMAIN_INVALID} o {@code DOMAIN_TAKEN}, o los que lancen los
     *    inicializadores al validar al administrador.
     */
    TenantRegistrationResult register(TenantRegistration registration);

    /**
     * Function: isSlugAvailable
     *
     * Parameters:
     *
     *    slug - Identificador propuesto.
     *
     * Returns:
     *
     *    true si es válido y no está usado por otra institución ni por un hostname existente.
     */
    boolean isSlugAvailable(String slug);
}
