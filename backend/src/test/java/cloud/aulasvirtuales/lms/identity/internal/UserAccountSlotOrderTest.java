package cloud.aulasvirtuales.lms.identity.internal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.identity.NewUser;
import cloud.aulasvirtuales.lms.identity.UserSlotGuard;
import cloud.aulasvirtuales.lms.identity.internal.domain.AppUser;
import cloud.aulasvirtuales.lms.identity.internal.repo.AppUserRepository;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import cloud.aulasvirtuales.lms.shared.security.PasswordPolicy;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

/**
 * El tope del plan toma un bloqueo asesor por institución ({@code billing:users}) hasta el fin de la transacción del alta: el hash de
 * la contraseña (caro a propósito) va antes, para no serializar las altas de la institución mientras se calcula.
 */
class UserAccountSlotOrderTest {

    private final AppUserRepository users = mock(AppUserRepository.class);
    private final PasswordHasher hasher = mock(PasswordHasher.class);
    private final UserSlotGuard guard = mock(UserSlotGuard.class);
    private UserAccountService service;

    @BeforeEach
    void setUp() {
        when(hasher.hash(anyString())).thenReturn("{argon2}hash");
        when(users.saveAndFlush(any(AppUser.class))).thenAnswer(inv -> inv.getArgument(0));
        service = new UserAccountService(users, hasher, mock(PasswordPolicy.class), mock(SecurityPolicies.class), mock(LoginAttemptService.class),
                new StaticListableBeanFactory(Map.of("guard", guard)).getBeanProvider(UserSlotGuard.class), mock(Messages.class),
                mock(org.springframework.context.ApplicationEventPublisher.class));
    }

    @Test
    void theSlotIsTakenAfterHashingAndRightBeforeSaving() {
        service.create(new NewUser("ana", "ana@x.test", "Ana", "ClaveLarga123", "es"));
        InOrder order = inOrder(hasher, guard, users);
        order.verify(hasher).hash("ClaveLarga123");
        order.verify(guard).requireSlot();
        order.verify(users).saveAndFlush(any(AppUser.class));
    }

    @Test
    void aFullPlanStillSavesNothing() {
        doThrow(new DomainException(ErrorCode.PLAN_LIMIT_REACHED, 5, 5)).when(guard).requireSlot();
        assertThatThrownBy(() -> service.create(new NewUser("ana", "ana@x.test", "Ana", "ClaveLarga123", "es")))
                .isInstanceOf(DomainException.class).extracting("code").isEqualTo(ErrorCode.PLAN_LIMIT_REACHED);
        verify(users, never()).saveAndFlush(any(AppUser.class));
    }
}
