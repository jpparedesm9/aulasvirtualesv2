package cloud.aulasvirtuales.lms.notification.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.notification.NotificationType;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;

/**
 * Todo tipo registrado (salvo los {@code test.*}, sin textos) debe traer sus seis textos en es y en en: si falta uno,
 * {@code Messages} devolvería la clave tal cual al usuario.
 */
class NotificationMessagesCompletenessTest extends AbstractIntegrationTest {

    private static final List<String> TYPE_KEYS = List.of("title", "body", "email.subject", "email.body", "pref.label", "pref.description");
    private static final List<String> COMMON_KEYS = List.of("notification.email.footer", "notification.unknown.title", "notification.unknown.body");

    @Autowired NotificationTypeRegistry registry;

    @Test
    void everyRegisteredTypeHasAllItsTextsInBothLanguages() throws IOException {
        List<String> required = new ArrayList<>(COMMON_KEYS);
        for (NotificationType type : registry.all()) {
            if (type.code().startsWith("test.")) continue;
            TYPE_KEYS.forEach(key -> required.add("notification." + type.code() + "." + key));
        }
        assertThat(required).contains("notification.system.test.pref.label");

        for (String file : List.of("messages.properties", "messages_en.properties")) {
            Properties texts = load(file);
            List<String> missing = required.stream().filter(key -> texts.getProperty(key, "").isBlank()).toList();
            assertThat(missing).as("claves sin texto en %s", file).isEmpty();
        }
    }

    /** Se lee cada fichero por separado: un {@code ResourceBundle} heredaría las claves del base y taparía las que faltan en inglés. */
    private static Properties load(String file) throws IOException {
        try (Reader in = new InputStreamReader(new ClassPathResource(file).getInputStream(), StandardCharsets.UTF_8)) {
            Properties texts = new Properties();
            texts.load(in);
            return texts;
        }
    }
}
