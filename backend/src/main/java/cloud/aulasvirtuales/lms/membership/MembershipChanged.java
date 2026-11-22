package cloud.aulasvirtuales.lms.membership;

import java.util.UUID;

/**
 * Class: MembershipChanged
 *
 * La membresía de {@code userId} en {@code tenantId} empezó o terminó. Se publica SIEMPRE después del commit (los oyentes leen
 * en una transacción nueva lo ya confirmado) y fuera de cualquier contexto de institución.
 */
public record MembershipChanged(UUID tenantId, UUID userId) { }
