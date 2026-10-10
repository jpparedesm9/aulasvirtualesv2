package cloud.aulasvirtuales.lms.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.site.internal.MaintenanceService;
import cloud.aulasvirtuales.lms.site.internal.domain.SiteMaintenanceEntity;
import cloud.aulasvirtuales.lms.site.internal.repo.SiteMaintenanceRepository;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import cloud.aulasvirtuales.lms.tenancy.TenantLookup;
import cloud.aulasvirtuales.lms.tenancy.TenantStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Tabla de la regla active = hold || (enabled && ventana) con reloj fijo (Review Focus 3). */
class MaintenanceStateTest {

    static final Instant NOW = Instant.parse("2026-10-09T12:00:00Z");
    static final Instant PAST = NOW.minusSeconds(3600);
    static final Instant FUTURE = NOW.plusSeconds(3600);
    final UUID tenant = UUID.randomUUID();

    SiteMaintenanceRepository repo = mock(SiteMaintenanceRepository.class);
    TenantLookup tenants = mock(TenantLookup.class);
    Messages messages = mock(Messages.class);
    MaintenanceService service;

    MaintenanceStateTest() {
        when(tenants.byId(tenant)).thenReturn(Optional.of(new TenantInfo(tenant, "t", "T", TenantStatus.ACTIVE, "es", List.of("es", "en"), Map.of(), "t.test")));
        when(messages.get(any(java.util.Locale.class), any(String.class))).thenAnswer(i -> i.getArgument(1));
        service = new MaintenanceService(repo, tenants, messages, JsonMapper.builder().build(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    SiteMaintenanceState state(boolean enabled, Instant starts, Instant ends, boolean hold) {
        SiteMaintenanceEntity e = new SiteMaintenanceEntity(tenant);
        e.update(enabled, "{\"es\":\"Cerrado\"}", "{\"es\":\"Volvemos pronto\"}", starts, ends, true, null);
        if (hold) e.setPlatformHold(true, "Retenido por la plataforma", null);
        when(repo.findById(tenant)).thenReturn(Optional.of(e));
        return service.state(tenant, NOW);
    }

    @Test
    void noRowMeansInactive() {
        when(repo.findById(tenant)).thenReturn(Optional.empty());
        assertThat(service.state(tenant, NOW).active()).isFalse();
    }

    @Test
    void offIsInactive() { assertThat(state(false, null, null, false).active()).isFalse(); }

    @Test
    void enabledWithoutWindowIsActive() {
        SiteMaintenanceState s = state(true, null, null, false);
        assertThat(s.active()).isTrue();
        assertThat(s.title()).isEqualTo("Cerrado");
        assertThat(s.message()).isEqualTo("Volvemos pronto");
        assertThat(s.endsAt()).isNull();
    }

    @Test
    void beforeStartsAtIsInactive() { assertThat(state(true, FUTURE, null, false).active()).isFalse(); }

    @Test
    void insideTheWindowIsActive() {
        SiteMaintenanceState s = state(true, PAST, FUTURE, false);
        assertThat(s.active()).isTrue();
        assertThat(s.endsAt()).isEqualTo(FUTURE);
        assertThat(s.showEndsAt()).isTrue();
    }

    @Test
    void afterEndsAtIsInactiveEvenIfEnabled() { assertThat(state(true, PAST.minusSeconds(60), PAST, false).active()).isFalse(); }

    @Test
    void endsAtIsExclusiveAndStartsAtInclusive() {
        assertThat(state(true, null, NOW, false).active()).isFalse();
        assertThat(state(true, NOW, null, false).active()).isTrue();
    }

    @Test
    void onlyEndsAtInTheFutureIsActive() { assertThat(state(true, null, FUTURE, false).active()).isTrue(); }

    @Test
    void platformHoldAloneIsActiveAndOverridesTheWindow() {
        assertThat(state(false, null, null, true).active()).isTrue();
        assertThat(state(true, null, PAST, true).active()).isTrue();
    }

    @Test
    void anActiveStateNeverHasNullTextsEvenWithNothingConfigured() {
        SiteMaintenanceEntity e = new SiteMaintenanceEntity(tenant);
        e.setPlatformHold(true, null, null);
        when(repo.findById(tenant)).thenReturn(Optional.of(e));
        SiteMaintenanceState s = service.state(tenant, NOW);
        assertThat(s.active()).isTrue();
        assertThat(s.title()).isEqualTo("site.maintenance.default-title");
        assertThat(s.message()).isEqualTo("site.maintenance.default-message");
    }

    @Test
    void aPlatformHoldWithMessageReplacesTheTenantTexts() {
        SiteMaintenanceState s = state(false, null, null, true);
        assertThat(s.title()).isEqualTo("site.maintenance.default-title");
        assertThat(s.message()).isEqualTo("Retenido por la plataforma");
        SiteMaintenanceState both = state(true, null, null, true);
        assertThat(both.message()).isEqualTo("Retenido por la plataforma");
    }

    @Test
    void aPlatformHoldWithoutMessageKeepsTheTenantTexts() {
        SiteMaintenanceEntity e = new SiteMaintenanceEntity(tenant);
        e.update(false, "{\"es\":\"Cerrado\"}", "{\"es\":\"Volvemos pronto\"}", null, null, false, null);
        e.setPlatformHold(true, null, null);
        when(repo.findById(tenant)).thenReturn(Optional.of(e));
        SiteMaintenanceState s = service.state(tenant, NOW);
        assertThat(s.title()).isEqualTo("Cerrado");
        assertThat(s.message()).isEqualTo("Volvemos pronto");
    }

    @Test
    void endsAtOnlyComesFromTheTenantsOwnActiveWindow() {
        // retención con una ventana propia apagada o vencida: sin fin estimado
        assertThat(state(false, null, FUTURE, true).endsAt()).isNull();
        assertThat(state(false, null, FUTURE, true).showEndsAt()).isFalse();
        assertThat(state(true, null, PAST, true).endsAt()).isNull();
        // la retención no termina con la ventana de la institución
        assertThat(state(true, PAST, FUTURE, true).endsAt()).isNull();
        // inactiva: nunca hay fin
        assertThat(state(false, null, FUTURE, false).endsAt()).isNull();
        assertThat(state(true, FUTURE, FUTURE.plusSeconds(60), false).endsAt()).isNull();
    }

    @Test
    void isActiveIsTheCheapRuleOverTheCachedSnapshot() {
        SiteMaintenanceEntity e = new SiteMaintenanceEntity(tenant);
        e.update(true, "{}", "{}", null, FUTURE, false, null);
        when(repo.findById(tenant)).thenReturn(Optional.of(e));
        assertThat(service.isActive(tenant)).isTrue();
        e.update(true, "{}", "{}", FUTURE, null, false, null);     // la caché de 5 s aún tiene la ventana anterior
        assertThat(service.isActive(tenant)).isTrue();
        service.invalidate(tenant);
        assertThat(service.isActive(tenant)).isFalse();             // aún no empieza
    }

    @Test
    void publicStateWithoutAnInstitutionIsInactiveInsteadOfThrowing() {
        cloud.aulasvirtuales.lms.shared.tenant.TenantContext.clear();
        var s = service.publicState(java.util.Locale.forLanguageTag("es"));
        assertThat(s.active()).isFalse();
        assertThat(s.endsAt()).isNull();
        assertThat(s.window()).isEqualTo(new MaintenanceService.Window(false, false, null, null));
        cloud.aulasvirtuales.lms.shared.tenant.TenantContext.runAs(cloud.aulasvirtuales.lms.shared.tenant.TenantContext.PLATFORM, () -> {
            assertThat(service.publicState(java.util.Locale.forLanguageTag("es")).active()).isFalse();
        });
    }
}
