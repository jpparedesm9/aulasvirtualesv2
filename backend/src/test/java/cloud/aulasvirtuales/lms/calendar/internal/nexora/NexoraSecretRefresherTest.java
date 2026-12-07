package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.support.BunnyTestSettings;
import cloud.aulasvirtuales.lms.support.FakeNexora;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Picking up a webhook secret rotated at Nexora: it is stored when it changed and every failure stays out of the logs but its class. */
@ExtendWith(OutputCaptureExtension.class)
class NexoraSecretRefresherTest extends AbstractIntegrationTest {

    static final String KEY = "nx_RefresherKeySecret1234";
    static final String OLD_SECRET = "whsec-old-secret-0000000001";

    @Autowired NexoraSecretRefresher refresher;
    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;

    final FakeNexora fake = FakeNexora.get();
    UUID rootId;

    @BeforeEach
    void setUp() {
        fake.reset();
        rootId = BunnyTestSettings.rootId(dataSource);
    }

    @AfterEach
    void clear() {
        for (String k : SettingKeys.NEXORA) settings.clear(rootId, k);
    }

    void configure() { settings.update(rootId, Map.of(SettingKeys.NEXORA_API_KEY, KEY, SettingKeys.NEXORA_WEBHOOK_SECRET, OLD_SECRET)); }

    String stored() { return settings.fresh().values().get(SettingKeys.NEXORA_WEBHOOK_SECRET); }

    @Test
    void storesRotatedSecret() {
        configure();
        fake.setSecret("whsec-rotated-secret-000000002");

        refresher.refresh();

        assertThat(stored()).isEqualTo("whsec-rotated-secret-000000002");
        var req = fake.requests().stream().filter(q -> q.path().equals("/v1/integration/connect")).findFirst().orElseThrow();
        assertThat(req.authorization()).isEqualTo("Bearer " + KEY);
        // it only collects the secret: the registered URL is not touched
        assertThat(req.body()).doesNotContain("webhookUrl");
        // a system change leaves no administrator audit entry and never prints the secret
        for (var e : settings.recentAudit(50)) assertThat(e.action() + " " + e.key() + " " + e.detail()).doesNotContain("whsec-rotated");
    }

    @Test
    void doesNotWriteWhenTheSecretIsTheSame() {
        configure();
        fake.setSecret(OLD_SECRET);
        long before = settings.fresh().version();

        refresher.refresh();

        assertThat(fake.requests()).hasSize(1);
        assertThat(stored()).isEqualTo(OLD_SECRET);
        assertThat(settings.fresh().version()).isEqualTo(before);
    }

    @Test
    void doesNotConnectNorStoreWhenNoSecretIsStored() {
        // a key without a stored secret has not been connected by an administrator: "connect" with no URL registers nothing at Nexora
        settings.update(rootId, Map.of(SettingKeys.NEXORA_API_KEY, KEY));
        fake.setSecret("whsec-first-secret-0000000003");

        refresher.refresh();

        assertThat(fake.requests()).isEmpty();
        assertThat(stored()).isNull();
    }

    @Test
    void doesNothingWhenUnconfigured() {
        refresher.refresh();

        assertThat(fake.requests()).isEmpty();
        assertThat(stored()).isNull();
    }

    @Test
    void swallowsFailuresWithoutLoggingBodies(CapturedOutput output) {
        configure();
        fake.setSecret("whsec-never-stored-00000004");
        fake.failNextWith(500, "INTERNAL_ERROR");

        assertThatCode(refresher::refresh).doesNotThrowAnyException();

        assertThat(stored()).isEqualTo(OLD_SECRET);
        assertThat(output.getAll()).contains("NexoraException").doesNotContain(FakeNexora.ERROR_MARKER).doesNotContain(KEY)
                .doesNotContain(OLD_SECRET).doesNotContain("whsec-never-stored");
    }

    @Test
    void swallowsAnUnreadableAnswerToo(CapturedOutput output) {
        configure();
        fake.failNextWithBody(200, "<html>not json</html>");

        assertThatCode(refresher::refresh).doesNotThrowAnyException();

        assertThat(stored()).isEqualTo(OLD_SECRET);
        assertThat(output.getAll()).doesNotContain("not json").doesNotContain(KEY);
    }
}
