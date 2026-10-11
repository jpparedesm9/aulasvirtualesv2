package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.support.TestNotificationTypes;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class NotificationRendererTest extends AbstractIntegrationTest {

    @Autowired NotificationRenderer renderer;

    @Test
    void rendersTitleAndBodyWithTheParamsInTheRequestedLanguage() {
        var es = renderer.render("system.test", List.of("Ana"), Locale.forLanguageTag("es"));
        assertThat(es.title()).isEqualTo("Aviso de prueba");
        assertThat(es.body()).isEqualTo("Hola Ana, este es un aviso de prueba de la plataforma.");

        var en = renderer.render("system.test", List.of("Ana"), Locale.ENGLISH);
        assertThat(en.title()).isEqualTo("Test notification");
        assertThat(en.body()).isEqualTo("Hello Ana, this is a test notification from the platform.");
    }

    @Test
    void anUnknownTypeRendersTheGenericTextWithoutThrowing() {
        var es = renderer.render("retired.type", List.of("x"), Locale.forLanguageTag("es"));
        assertThat(es.title()).isEqualTo("Aviso");
        assertThat(es.body()).isEqualTo("Este aviso ya no está disponible.");

        var en = renderer.render("retired.type", List.of(), Locale.ENGLISH);
        assertThat(en.title()).isEqualTo("Notification");
        assertThat(en.body()).isEqualTo("This notification is no longer available.");
    }

    @Test
    void aRegisteredTypeWithoutTextsShowsItsKeys() {
        var r = renderer.render(TestNotificationTypes.ALL, List.of(), Locale.ENGLISH);
        assertThat(r.title()).isEqualTo("notification.test.all.title");
        assertThat(r.body()).isEqualTo("notification.test.all.body");
    }
}
