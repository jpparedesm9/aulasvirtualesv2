package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.identity.UserAccount;
import cloud.aulasvirtuales.lms.identity.UserAccount.UserStatusView;
import cloud.aulasvirtuales.lms.notification.NotificationMode;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import cloud.aulasvirtuales.lms.shared.i18n.Messages;
import cloud.aulasvirtuales.lms.tenancy.TenantInfo;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.context.support.StaticMessageSource;

/** Usa los ficheros {@code messages*.properties} reales, configurados como en {@code I18nConfig}. */
class NotificationEmailComposerTest {

    private static final String LINK = "https://aula.example.test/courses/1";
    private static final String PREFS = "https://aula.example.test/profile/notifications";
    private static final NotificationType TEST_TYPE = new NotificationType("system.test", NotificationMode.ALL, true);

    private final NotificationEmailComposer composer = new NotificationEmailComposer(messages());
    private final TenantInfo tenant = new TenantInfo(UUID.randomUUID(), "t", "Aula", null, "es",
            List.of("es", "en"), null, "aula.example.test");

    private static Messages messages() {
        ResourceBundleMessageSource ms = new ResourceBundleMessageSource();
        ms.setBasename("messages");
        ms.setDefaultEncoding("UTF-8");
        ms.setDefaultLocale(Locale.forLanguageTag("es"));
        ms.setFallbackToSystemLocale(false);
        return new Messages(ms);
    }

    private UserAccount user(String locale) {
        return new UserAccount(UUID.randomUUID(), tenant.id(), "ana", "ana@example.test", "Ana",
                UserStatusView.ACTIVE, locale, "UTC", "PASSWORD", false, null, true, null);
    }

    @Test
    void componeEnEspanolConEnlaceAbsolutoYPie() {
        var composed = composer.compose(TEST_TYPE, List.of("Ana"), "/courses/1", user("es"), tenant);

        assertThat(composed.subject()).isEqualTo("Aviso de prueba");
        assertThat(composed.body()).contains("Ana").contains("prueba");
        assertThat(composed.body()).contains(LINK).contains(PREFS);
        assertThat(composed.body()).doesNotContain("notification.");
    }

    @Test
    void laVersionHtmlLlevaLaMarcaElTituloElBotonYElPie() {
        var composed = composer.compose(TEST_TYPE, List.of("Ana <b>"), "/courses/1", user("es"), tenant);

        assertThat(composed.html()).startsWith("<!DOCTYPE html><html lang=\"es\">")
                .contains(">Aula</td>")
                .contains(">Aviso de prueba</h1>")
                .contains("href=\"" + LINK + "\"").contains(">Abrir en la plataforma</a>")
                .contains("href=\"" + PREFS + "\"")
                .contains("Ana &lt;b&gt;").doesNotContain("Ana <b>")
                .doesNotContain("notification.");
    }

    @Test
    void componeEnInglesSegunElIdiomaDelDestinatario() {
        var composed = composer.compose(TEST_TYPE, List.of("Ana"), "/courses/1", user("en"), tenant);

        assertThat(composed.subject()).isEqualTo("Test notification");
        assertThat(composed.body()).contains("test").contains(LINK).contains(PREFS);
        assertThat(composed.body()).doesNotContain("notification.").doesNotContain("prueba");
    }

    @Test
    void sinEnlaceNoAniadeLineaDeEnlace() {
        var composed = composer.compose(TEST_TYPE, List.of("Ana"), null, user("es"), tenant);

        assertThat(composed.body()).doesNotContain(LINK).doesNotContain("null").contains(PREFS);
    }

    @Test
    void losParametrosSeInsertanComoValorYNoComoPlantilla() {
        String hostile = "Ana {1} 'x'\nY";
        var composed = composer.compose(TEST_TYPE, List.of(hostile), "/courses/1", user("es"), tenant);
        var baseline = composer.compose(TEST_TYPE, List.of("Ana"), "/courses/1", user("es"), tenant);

        assertThat(composed.body()).contains(hostile).contains(LINK).contains(PREFS);
        assertThat(composed.body().replace(hostile, "Ana")).isEqualTo(baseline.body());
    }

    @Test
    void elAsuntoNoLlevaCaracteresDeControlPeroElCuerpoConservaLosSaltos() {
        StaticMessageSource ms = new StaticMessageSource();
        ms.addMessage("notification.system.test.email.subject", Locale.forLanguageTag("es"), "Hola {0}");
        ms.addMessage("notification.system.test.email.body", Locale.forLanguageTag("es"), "Cuerpo {0}");
        ms.addMessage("notification.email.footer", Locale.forLanguageTag("es"), "Pie {0}");
        var staticComposer = new NotificationEmailComposer(new Messages(ms));
        String hostile = "Ana\r\nBcc: x@y.test";

        var composed = staticComposer.compose(TEST_TYPE, List.of(hostile), null, user("es"), tenant);

        assertThat(composed.subject()).isEqualTo("Hola Ana Bcc: x@y.test");
        assertThat(composed.subject()).doesNotContainPattern("\\p{Cntrl}");
        assertThat(composed.body()).contains(hostile);
    }
}
