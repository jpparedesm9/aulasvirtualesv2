package cloud.aulasvirtuales.lms.auth.internal.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.billing.Entitlement;
import cloud.aulasvirtuales.lms.billing.Entitlements;
import cloud.aulasvirtuales.lms.billing.PlanKind;
import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.platform.PlatformAccount;
import cloud.aulasvirtuales.lms.platform.PlatformAccounts;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * {@code /api/auth/me} se carga en cada página: un fallo del cálculo del plan no puede tumbarla (degrada a {@code entitlement: null}).
 * Prueba unitaria a propósito: un contexto de Spring propio (con un {@code Entitlements} que falla) agota las conexiones de Postgres
 * de la suite completa.
 */
@ExtendWith(OutputCaptureExtension.class)
class AuthControllerMeTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID tenantId = UUID.randomUUID();
    private final UserAccounts accounts = mock(UserAccounts.class);
    private final Permissions permissions = mock(Permissions.class);
    private final Entitlements entitlements = mock(Entitlements.class);
    private AuthController controller;

    @BeforeEach
    void setUp() {
        when(accounts.findById(userId)).thenReturn(Optional.of(new UserAccount(userId, tenantId, "ana", "ana@x.test", "Ana",
                UserAccount.UserStatusView.ACTIVE, "es", null, "LOCAL", false, null, true, null)));
        when(permissions.rolesOf(userId)).thenReturn(List.of("admin"));
        when(permissions.capabilitiesOf(userId)).thenReturn(List.of("billing:manage"));
        // solo me() se ejecuta: las dependencias de login/refresh no se usan
        controller = new AuthController(null, null, accounts, null, permissions, null, null, entitlements, true);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AuthenticatedPrincipal(userId, tenantId, AuthenticatedPrincipal.Kind.USER, "es"), null, List.of()));
    }

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    @Test
    void meAnswersWithANullEntitlementWhenBillingFails(CapturedOutput output) {
        when(entitlements.current()).thenThrow(new IllegalStateException("billing down: secret detail"));
        AuthDtos.MeResponse me = controller.me();
        assertThat(me.email()).isEqualTo("ana@x.test");
        assertThat(me.entitlement()).isNull();
        assertThat(output.getOut()).contains("IllegalStateException").doesNotContain("secret detail");
    }

    @Test
    void meCarriesTheEntitlementWhenBillingWorks() {
        Entitlement basic = new Entitlement("BASIC", PlanKind.TIERED, 20, 3, true, true, null, null, false);
        when(entitlements.current()).thenReturn(basic);
        assertThat(controller.me().entitlement()).isEqualTo(basic);
    }

    /** Spec frente C §9: el participante ve su cédula en el perfil (solo la suya: {@code /me} responde por quien llama). */
    @Test
    void meCarriesTheOwnNationalId() {
        when(accounts.findById(userId)).thenReturn(Optional.of(new UserAccount(userId, tenantId, "ana", "ana@x.test", "Ana",
                UserAccount.UserStatusView.ACTIVE, "es", null, "LOCAL", false, null, true, "0102030405")));
        assertThat(controller.me().nationalId()).isEqualTo("0102030405");
    }

    @Test
    void meWithoutANationalIdSendsNull() {
        assertThat(controller.me().nationalId()).isNull();
    }

    @Test
    void platformAccountHasNoNationalId() {
        UUID platformId = UUID.randomUUID();
        PlatformAccounts platform = mock(PlatformAccounts.class);
        when(platform.findById(platformId)).thenReturn(Optional.of(new PlatformAccount(platformId, "root@x.test")));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AuthenticatedPrincipal(platformId, null, AuthenticatedPrincipal.Kind.PLATFORM, "es"), null, List.of()));
        AuthDtos.MeResponse me = new AuthController(null, null, accounts, platform, permissions, null, null, entitlements, true).me();
        assertThat(me.kind()).isEqualTo("PLATFORM");
        assertThat(me.nationalId()).isNull();
    }
}
