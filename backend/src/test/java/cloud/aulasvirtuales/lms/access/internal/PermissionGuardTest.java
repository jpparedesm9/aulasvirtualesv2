package cloud.aulasvirtuales.lms.access.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.access.Capabilities;
import cloud.aulasvirtuales.lms.access.Permissions;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class PermissionGuardTest {

    final Permissions permissions = mock(Permissions.class);
    final PermissionGuard guard = new PermissionGuard(permissions);
    final UUID tenant = UUID.randomUUID();
    final UUID user = UUID.randomUUID();

    @AfterEach
    void clear() {
        TenantContext.clear();
        SecurityContextHolder.clearContext();
    }

    private void authenticate(AuthenticatedPrincipal.Kind kind, UUID principalTenant) {
        var p = new AuthenticatedPrincipal(user, principalTenant, kind, "es");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(p, null, List.of()));
    }

    @Test
    void userInMatchingTenantDelegates() {
        when(permissions.has(user, Capabilities.USERS_MANAGE)).thenReturn(true);
        TenantContext.set(tenant);
        authenticate(AuthenticatedPrincipal.Kind.USER, tenant);
        assertThat(guard.has(Capabilities.USERS_MANAGE)).isTrue();
        verify(permissions).has(user, Capabilities.USERS_MANAGE);
    }

    @Test
    void platformContextDenies() {
        when(permissions.has(user, Capabilities.USERS_MANAGE)).thenReturn(true);
        TenantContext.set(TenantContext.PLATFORM);
        authenticate(AuthenticatedPrincipal.Kind.USER, TenantContext.PLATFORM);
        assertThat(guard.has(Capabilities.USERS_MANAGE)).isFalse();
        verifyNoInteractions(permissions);
    }

    @Test
    void emptyContextDenies() {
        authenticate(AuthenticatedPrincipal.Kind.USER, tenant);
        assertThat(guard.has(Capabilities.USERS_MANAGE)).isFalse();
        verifyNoInteractions(permissions);
    }

    @Test
    void noPrincipalDenies() {
        TenantContext.set(tenant);
        assertThat(guard.has(Capabilities.USERS_MANAGE)).isFalse();
        verifyNoInteractions(permissions);
    }

    @Test
    void platformPrincipalDenies() {
        TenantContext.set(tenant);
        authenticate(AuthenticatedPrincipal.Kind.PLATFORM, tenant);
        assertThat(guard.has(Capabilities.USERS_MANAGE)).isFalse();
        verifyNoInteractions(permissions);
    }

    @Test
    void tenantMismatchDenies() {
        when(permissions.has(user, Capabilities.USERS_MANAGE)).thenReturn(true);
        TenantContext.set(tenant);
        authenticate(AuthenticatedPrincipal.Kind.USER, UUID.randomUUID());
        assertThat(guard.has(Capabilities.USERS_MANAGE)).isFalse();
        verifyNoInteractions(permissions);
    }
}
