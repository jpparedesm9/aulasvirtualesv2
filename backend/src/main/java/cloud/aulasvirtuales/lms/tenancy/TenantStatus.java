package cloud.aulasvirtuales.lms.tenancy;

/**
 * Enum: TenantStatus
 *
 * Estado de una institución.
 *
 * - PENDING: en proceso de registro; no resuelve por host hasta terminar.
 * - ACTIVE: operativa.
 * - SUSPENDED: suspendida por la plataforma; solo sigue resolviendo la verificación pública de certificados.
 */
public enum TenantStatus { PENDING, ACTIVE, SUSPENDED }
