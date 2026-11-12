package cloud.aulasvirtuales.lms.tenancy.internal.resolve;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class TenantLocaleResolverTest {

    @AfterEach
    void clear() { SecurityContextHolder.clearContext(); }

    private static TenantLookup lookupWith(TenantInfo tenant) {
        return new TenantLookup() {
            public Optional<TenantInfo> current() { return Optional.ofNullable(tenant); }
            public TenantInfo require() { return tenant; }
            public Optional<TenantInfo> byId(UUID id) { return Optional.ofNullable(tenant); }
            public Optional<UUID> resolveHost(String host) { return Optional.empty(); }
            public Optional<UUID> resolveHostForVerification(String host) { return Optional.empty(); }
            public List<UUID> activeTenantIds() { return List.of(); }
            public List<String> verifiedCustomHostnames() { return List.of(); }
            public void evict(UUID tenantId) { }
            public boolean isPlatformHost(String host) { return false; }
        };
    }

    private static TenantInfo tenant(String defaultLocale, String... supported) {
        return new TenantInfo(UUID.randomUUID(), "t", "T", TenantStatus.ACTIVE, defaultLocale,
                List.of(supported), Map.of(), "t.aulasvirtuales.cloud");
    }

    private static MockHttpServletRequest request(String acceptLanguage) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        if (acceptLanguage != null) r.addHeader("Accept-Language", acceptLanguage);
        return r;
    }

    private final TenantInfo es = tenant("es", "es", "en");

    @Test
    void supportedHeaderLanguageWins() {
        assertThat(new TenantLocaleResolver(lookupWith(es)).resolveLocale(request("en"))).isEqualTo(Locale.ENGLISH);
    }

    @Test
    void unsupportedHeaderFallsBackToTenantDefault() {
        assertThat(new TenantLocaleResolver(lookupWith(es)).resolveLocale(request("fr"))).isEqualTo(Locale.forLanguageTag("es"));
    }

    @Test
    void malformedHeaderFallsBackToTenantDefaultWithoutException() {
        TenantLocaleResolver resolver = new TenantLocaleResolver(lookupWith(es));
        for (String bad : List.of("en_US;q=abc", "en_US", "en;q=abc", "*;q=2")) {
            assertThat(resolver.resolveLocale(request(bad))).as(bad).isEqualTo(Locale.forLanguageTag("es"));
        }
    }

    @Test
    void noHeaderAndNoTenantYieldsSpanish() {
        assertThat(new TenantLocaleResolver(lookupWith(null)).resolveLocale(request(null))).isEqualTo(Locale.forLanguageTag("es"));
    }

    @Test
    void principalLocaleIsNormalizedToLanguage() {
        var principal = new AuthenticatedPrincipal(UUID.randomUUID(), UUID.randomUUID(), AuthenticatedPrincipal.Kind.USER, "en-GB");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));

        assertThat(new TenantLocaleResolver(lookupWith(es)).resolveLocale(request("es"))).isEqualTo(Locale.ENGLISH);
    }
}
