package cloud.aulasvirtuales.lms.tenancy;

import org.springframework.core.Ordered;

/**
 * Interface: TenantInitializer
 *
 * Punto de extensión del registro de instituciones: cada módulo que necesita datos iniciales por institución (administrador, roles,
 * ajustes...) registra un bean. Se ejecutan en el orden de {@link Ordered#getOrder()} y cada uno abre su propia transacción dentro
 * del contexto de la institución. Si uno falla, {@code TenantProvisioningService} borra la institución entera (el borrado en cascada
 * limpia lo ya escrito). Por eso el orden importa: el de identidad va antes que el de acceso, que necesita el administrador.
 */
public interface TenantInitializer extends Ordered {

    /**
     * Function: validate
     *
     * Validación previa sin efectos: se ejecuta antes de escribir nada. {@code ctx.tenantId()} aún es nulo.
     *
     * Parameters:
     *
     *    ctx - Datos del registro.
     *
     * Throws:
     *
     *    DomainException si los datos no son aceptables.
     */
    default void validate(TenantProvisioningContext ctx) { }

    /**
     * Function: initialize
     *
     * Escribe los datos iniciales del módulo para la institución nueva (ya existe en estado PENDING).
     *
     * Parameters:
     *
     *    ctx - Datos del registro, con el id de la institución.
     */
    void initialize(TenantProvisioningContext ctx);
}
