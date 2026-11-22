package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

/**
 * Class: TenantStatusChanged
 *
 * Evento: El estado de la institución {@code tenantId} cambió de {@code from} a {@code to} (nunca se publica si no cambia). Lo publica la
 * administración de la plataforma SIEMPRE después del commit y sin contexto de institución: los oyentes no deben unirse a la
 * transacción ya terminada del llamador.
 */
public record TenantStatusChanged(UUID tenantId, TenantStatus from, TenantStatus to) { }
