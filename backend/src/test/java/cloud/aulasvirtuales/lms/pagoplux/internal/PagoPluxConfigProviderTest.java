package cloud.aulasvirtuales.lms.pagoplux.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import cloud.aulasvirtuales.lms.billing.internal.BillingTestSupport;
import cloud.aulasvirtuales.lms.pagoplux.PagoPluxStatus;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.PagoPluxTestSettings;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.DataAccessResourceFailureException;

/** Configuración del módulo (spec docs/superpowers/specs/2026-11-18-pagoplux-diseno.md §4.1 y §6). */
class PagoPluxConfigProviderTest extends BillingTestSupport {

    @Autowired PagoPluxConfigProvider provider;
    @Autowired PagoPluxProperties props;
    @Autowired PagoPluxStatus status;

    @AfterEach
    void clearPagoPlux() { PagoPluxTestSettings.clear(settings, rootId); }

    private static PagoPluxConfig complete() {
        return new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", 400, 30, "BASE0");
    }

    @Test
    void readyOnlyWhenEveryFieldIsSet() {
        // el registro: completo está listo; cada campo ausente o en blanco lo deja sin listo
        assertThat(complete().ready()).isTrue();
        assertThat(complete().prod()).isFalse();
        assertThat(new PagoPluxConfig(true, "prod", "a@b.co", "Aulas", "c", "s", 0, 0, "BASE12").prod()).isTrue();
        assertThat(new PagoPluxConfig(true, "prod", "a@b.co", "Aulas", "c", "s", 0, 0, "BASE12").ready()).isTrue();
        List<PagoPluxConfig> incomplete = List.of(
                new PagoPluxConfig(true, null, "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", 400, 30, "BASE0"),
                new PagoPluxConfig(true, " ", "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", 400, 30, "BASE0"),
                new PagoPluxConfig(true, "sandbox", null, "Aulas", "cliente", "secreto-1234", 400, 30, "BASE0"),
                new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "", "cliente", "secreto-1234", 400, 30, "BASE0"),
                new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "Aulas", null, "secreto-1234", 400, 30, "BASE0"),
                new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "Aulas", "cliente", " ", 400, 30, "BASE0"),
                new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", null, 30, "BASE0"),
                new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", 400, null, "BASE0"));
        for (PagoPluxConfig c : incomplete) assertThat(c.ready()).as(c.toString()).isFalse();
        // la base del impuesto no es requisito (spec §4.7 y §6): sin ella rige BASE0 (lo resuelve el proveedor)
        assertThat(new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", 400, 30, null).ready()).isTrue();
        // «listo» no mira el interruptor: eso lo suma el estado
        assertThat(new PagoPluxConfig(false, "sandbox", "cobros@aulas.example", "Aulas", "cliente", "secreto-1234", 400, 30, "BASE0").ready()).isTrue();
        // el secreto nunca sale en el texto del registro
        assertThat(complete().toString()).doesNotContain("secreto-1234");

        // el proveedor: sin ajustes no hay nada; el modo por defecto es sandbox
        PagoPluxConfig empty = provider.current();
        assertThat(empty.ready()).isFalse();
        assertThat(empty.enabled()).isFalse();
        assertThat(empty.mode()).isEqualTo("sandbox");
        assertThat(empty.prod()).isFalse();

        PagoPluxTestSettings.configure(settings, rootId);
        PagoPluxConfig c = provider.current();
        assertThat(c.ready()).isTrue();
        assertThat(c.enabled()).isTrue();
        assertThat(c.mode()).isEqualTo("sandbox");
        assertThat(c.establishmentEmail()).isEqualTo(PagoPluxTestSettings.ESTABLISHMENT_EMAIL);
        assertThat(c.establishmentName()).isEqualTo(PagoPluxTestSettings.ESTABLISHMENT_NAME);
        assertThat(c.webhookClientId()).isEqualTo(PagoPluxTestSettings.WEBHOOK_CLIENT_ID);
        assertThat(c.webhookClientSecret()).isEqualTo(PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET);
        assertThat(c.feeBp()).isEqualTo(PagoPluxTestSettings.FEE_BP);
        assertThat(c.feeFixedCents()).isEqualTo(PagoPluxTestSettings.FEE_FIXED_CENTS);
        assertThat(c.taxMode()).isEqualTo(PagoPluxTestSettings.TAX_MODE);
        assertThat(provider.fresh()).isEqualTo(c);

        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_MODE, "prod"));
        assertThat(provider.current().prod()).isTrue();
        assertThat(provider.current().ready()).isTrue();

        // quitar cualquiera de los campos requeridos lo deja sin listo
        for (String key : List.of(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME,
                SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID, SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, SettingKeys.BILLING_PAGOPLUX_FEE_BP,
                SettingKeys.BILLING_PAGOPLUX_FEE_FIXED_CENTS)) {
            PagoPluxTestSettings.configure(settings, rootId);
            settings.clear(rootId, key);
            assertThat(provider.current().ready()).as("sin " + key).isFalse();
            assertThat(provider.fresh().ready()).as("sin " + key + " (fresh)").isFalse();
        }

        // sin base de impuesto sigue listo y rige BASE0 (spec §4.7); con una explícita se respeta
        PagoPluxTestSettings.configure(settings, rootId);
        settings.update(rootId, Map.of(SettingKeys.BILLING_PAGOPLUX_TAX_MODE, "BASE12"));
        assertThat(provider.current().taxMode()).isEqualTo("BASE12");
        settings.clear(rootId, SettingKeys.BILLING_PAGOPLUX_TAX_MODE);
        assertThat(provider.current().taxMode()).isEqualTo("BASE0");
        assertThat(provider.current().ready()).isTrue();
        assertThat(provider.fresh().taxMode()).isEqualTo("BASE0");
        assertThat(provider.fresh().ready()).isTrue();
    }

    @Test
    void freshOrThrowPropagatesAReadFailureWhileFreshAndCurrentStillSeeAnEmptyConfig() {
        PlatformSettings unreadable = mock(PlatformSettings.class);
        when(unreadable.fresh()).thenThrow(new DataAccessResourceFailureException("conexión caída"));
        when(unreadable.snapshot()).thenThrow(new DataAccessResourceFailureException("conexión caída"));
        PagoPluxConfigProvider broken = new PagoPluxConfigProvider(unreadable);

        // quien necesita distinguir «sin configurar» de «no se pudo leer» (el webhook) recibe el fallo
        assertThatThrownBy(broken::freshOrThrow).isInstanceOf(DataAccessResourceFailureException.class);
        // el comportamiento de siempre no cambia: una lectura fallida es una configuración vacía (cobros sin configurar)
        assertThat(broken.fresh().ready()).isFalse();
        assertThat(broken.fresh().webhookClientId()).isNull();
        assertThat(broken.current().ready()).isFalse();
    }

    @Test
    void freshOrThrowReadsWithoutCacheLikeFresh() {
        assertThat(provider.freshOrThrow().ready()).isFalse();   // sin ajustes no es un fallo: es una configuración vacía
        PagoPluxTestSettings.configure(settings, rootId);
        assertThat(provider.freshOrThrow()).isEqualTo(provider.fresh());
        assertThat(provider.freshOrThrow().webhookClientSecret()).isEqualTo(PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET);
    }

    @Test
    void missingNamesTheAbsentSettingsAndMatchesReady() {
        assertThat(complete().missing()).isEmpty();
        assertThat(new PagoPluxConfig(true, "sandbox", null, " ", "cliente", null, null, 30, null).missing()).containsExactly(
                SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET,
                SettingKeys.BILLING_PAGOPLUX_FEE_BP);
        assertThat(provider.current().missing()).contains(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_ID);
        assertThat(provider.current().ready()).isEqualTo(provider.current().missing().isEmpty());
    }

    @Test
    void anEstablishmentNameThatSanitizesToNothingMakesTheConfigNotReady() {
        // al Paybox el nombre viaja saneado (PayboxRename): uno que se queda sin nada dejaría la configuración «lista» con un parámetro vacío
        for (String name : new String[] {"&&&", "{}", "<>", "&= {}<>", " & ", "\u200b\u202e"}) {
            PagoPluxConfig c = new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", name, "cliente", "secreto-1234", 400, 30, "BASE0");
            assertThat(c.ready()).as("nombre «%s»", name).isFalse();
            assertThat(c.missing()).as("nombre «%s»", name).containsExactly(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME);
        }
        // con algo que sobreviva al saneado sí queda lista (aunque lo saneado difiera de lo guardado)
        for (String name : new String[] {"Aulas", "&Aulas&", "Ríos & Asociados", "2", "Ñandú"}) {
            assertThat(new PagoPluxConfig(true, "sandbox", "cobros@aulas.example", name, "cliente", "secreto-1234", 400, 30, "BASE0").ready())
                    .as("nombre «%s»", name).isTrue();
        }

        // la vista previa de un PUT que activa PagoPlux lo ve igual: el nombre saneado vacío no cuenta como presente
        PagoPluxTestSettings.configure(settings, rootId);
        assertThat(provider.afterApplying(Map.of(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "&&&")).missing())
                .containsExactly(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME);
        assertThat(provider.afterApplying(Map.of(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, "&Aulas&")).ready()).isTrue();
    }

    @Test
    void afterApplyingPreviewsAnUpdateWithoutWritingIt() {
        PagoPluxTestSettings.configure(settings, rootId);
        // blanco en un ajuste borra; el secreto en blanco se conserva; nulo no cambia; el resto se guarda recortado
        Map<String, String> changes = new HashMap<>();
        changes.put(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL, "  ");
        changes.put(SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET, " ");
        changes.put(SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME, null);
        changes.put(SettingKeys.PAGOPLUX_MODE, " prod ");
        changes.put(SettingKeys.BILLING_PAGOPLUX_FEE_BP, "250");
        PagoPluxConfig after = provider.afterApplying(changes);
        assertThat(after.establishmentEmail()).isNull();
        assertThat(after.webhookClientSecret()).isEqualTo(PagoPluxTestSettings.WEBHOOK_CLIENT_SECRET);
        assertThat(after.establishmentName()).isEqualTo(PagoPluxTestSettings.ESTABLISHMENT_NAME);
        assertThat(after.mode()).isEqualTo("prod");
        assertThat(after.feeBp()).isEqualTo(250);
        assertThat(after.missing()).containsExactly(SettingKeys.PAGOPLUX_ESTABLISHMENT_EMAIL);
        // nada se escribió
        assertThat(provider.fresh().establishmentEmail()).isEqualTo(PagoPluxTestSettings.ESTABLISHMENT_EMAIL);
        assertThat(provider.fresh().mode()).isEqualTo("sandbox");
        assertThat(provider.fresh().feeBp()).isEqualTo(PagoPluxTestSettings.FEE_BP);
        // borrar el modo vuelve al de por defecto
        assertThat(provider.afterApplying(Map.of(SettingKeys.PAGOPLUX_MODE, "")).mode()).isEqualTo("sandbox");
    }

    @Test
    void statusDisabledWithoutPepper() {
        PagoPluxTestSettings.configure(settings, rootId);
        PagoPluxProperties withPepper = new PagoPluxProperties("pimienta-de-prueba", true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30));
        PagoPluxProperties noPepper = new PagoPluxProperties("", true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30));
        PagoPluxProperties blankPepper = new PagoPluxProperties("   ", true, Duration.ofHours(2), Duration.ofMinutes(2), 10, 200, 5, Duration.ofMinutes(15), Duration.ofMinutes(30));

        assertThat(new PagoPluxStatusImpl(provider, withPepper).enabled()).isTrue();
        assertThat(new PagoPluxStatusImpl(provider, noPepper).enabled()).isFalse();
        assertThat(new PagoPluxStatusImpl(provider, blankPepper).enabled()).isFalse();

        // apagado por el administrador
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_ENABLED, "false"));
        assertThat(new PagoPluxStatusImpl(provider, withPepper).enabled()).isFalse();

        // encendido pero con la configuración incompleta
        settings.update(rootId, Map.of(SettingKeys.PAGOPLUX_ENABLED, "true"));
        assertThat(new PagoPluxStatusImpl(provider, withPepper).enabled()).isTrue();
        settings.clear(rootId, SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME);
        assertThat(new PagoPluxStatusImpl(provider, withPepper).enabled()).isFalse();

        // sin base de impuesto sigue activo: rige BASE0 (spec §4.7; §6 no la pide para activar)
        PagoPluxTestSettings.configure(settings, rootId);
        settings.clear(rootId, SettingKeys.BILLING_PAGOPLUX_TAX_MODE);
        assertThat(new PagoPluxStatusImpl(provider, withPepper).enabled()).isTrue();
    }

    @Test
    void contextStatusUsesTheTestPepper() {
        assertThat(props.hashPepper()).isEqualTo("test-pepper");
        assertThat(status.enabled()).isFalse();   // sin ajustes
        PagoPluxTestSettings.configure(settings, rootId);
        assertThat(status.enabled()).isTrue();
        settings.clear(rootId, SettingKeys.PAGOPLUX_WEBHOOK_CLIENT_SECRET);
        assertThat(status.enabled()).isFalse();
    }

    @Test
    void propertiesDefaults() {
        PagoPluxProperties d = new Binder(new MapConfigurationPropertySource(Map.of("app.pagoplux.hash-pepper", "x")))
                .bind("app.pagoplux", PagoPluxProperties.class).get();
        assertThat(d.hashPepper()).isEqualTo("x");
        assertThat(d.requireIdentificationMatch()).isTrue();
        assertThat(d.intentTtl()).isEqualTo(Duration.ofHours(2));
        assertThat(d.settlingRetryAfter()).isEqualTo(Duration.ofMinutes(2));

        PagoPluxProperties bound = new Binder(new MapConfigurationPropertySource(Map.of("app.pagoplux.require-identification-match", "false",
                "app.pagoplux.intent-ttl", "PT30M", "app.pagoplux.settling-retry-after", "PT10S")))
                .bind("app.pagoplux", PagoPluxProperties.class).get();
        assertThat(bound.hashPepper()).isEmpty();
        assertThat(bound.requireIdentificationMatch()).isFalse();
        assertThat(bound.intentTtl()).isEqualTo(Duration.ofMinutes(30));
        assertThat(bound.settlingRetryAfter()).isEqualTo(Duration.ofSeconds(10));
    }
}
