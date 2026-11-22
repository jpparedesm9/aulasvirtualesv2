package cloud.aulasvirtuales.lms.identity;

import java.util.UUID;

/**
 * Class: UserStatusChanged
 *
 * Evento: El estado de la cuenta {@code userId} cambió de {@code from} a {@code to} (nunca se publica si no cambia). Lo publica
 * {@link UserAccounts#update} SIEMPRE después del commit, sea quien sea el llamador, y sin contexto de institución: los oyentes fijan
 * la de {@code tenantId} y no deben unirse a la transacción ya terminada del llamador.
 */
public record UserStatusChanged(UUID tenantId, UUID userId, UserAccount.UserStatusView from, UserAccount.UserStatusView to) { }
