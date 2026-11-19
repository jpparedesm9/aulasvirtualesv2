package cloud.aulasvirtuales.lms.settings.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.settings.AuditEntry;
import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

class PlatformSettingServiceTest extends AbstractIntegrationTest {

    @Autowired PlatformSettings settings;
    @Autowired DataSource dataSource;
    @Autowired SettingsCipher cipher;

    JdbcClient jdbc;
    UUID actor;

    @BeforeEach
    void setUp() {
        jdbc = JdbcClient.create(dataSource);
        actor = UUID.randomUUID();
        jdbc.sql("insert into platform_user(id, email, password_hash) values (:id, :e, 'x')")
                .param("id", actor).param("e", "settings-" + actor + "@test").update();
    }

    @AfterEach
    void cleanUp() {
        jdbc.sql("delete from platform_setting").update();
        jdbc.sql("delete from platform_audit where actor = :a").param("a", actor).update();
        jdbc.sql("delete from platform_user where id = :a").param("a", actor).update();
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();
    }

    @Test
    void storesPlainValuesAndEncryptsSecrets() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_BUCKET, "aulas-prod", SettingKeys.STORAGE_SECRET_KEY, "super-secret-value"));

        assertThat(settings.fresh().values()).containsEntry(SettingKeys.STORAGE_BUCKET, "aulas-prod")
                .containsEntry(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value");
        byte[] stored = jdbc.sql("select value_cipher from platform_setting where key = :k").param("k", SettingKeys.STORAGE_SECRET_KEY)
                .query(byte[].class).single();
        assertThat(new String(stored)).doesNotContain("super-secret-value");
        assertThat(jdbc.sql("select value_plain from platform_setting where key = :k").param("k", SettingKeys.STORAGE_SECRET_KEY)
                .query(String.class).optional()).isEmpty();
    }

    @Test
    void viewMasksSecrets() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_ACCESS_KEY, "AKIA1234567890", SettingKeys.STORAGE_REGION, "auto"));

        List<SettingView> v = settings.view(SettingKeys.STORAGE);
        SettingView access = v.stream().filter(s -> s.key().equals(SettingKeys.STORAGE_ACCESS_KEY)).findFirst().orElseThrow();
        assertThat(access.secret()).isTrue();
        assertThat(access.set()).isTrue();
        assertThat(access.value()).isNull();
        assertThat(access.last4()).isEqualTo("7890");
        SettingView region = v.stream().filter(s -> s.key().equals(SettingKeys.STORAGE_REGION)).findFirst().orElseThrow();
        assertThat(region.value()).isEqualTo("auto");
        SettingView bucket = v.stream().filter(s -> s.key().equals(SettingKeys.STORAGE_BUCKET)).findFirst().orElseThrow();
        assertThat(bucket.set()).isFalse();
    }

    @Test
    void blankSecretKeepsTheStoredValueAndBlankPlainClearsIt() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value", SettingKeys.STORAGE_REGION, "auto"));

        settings.update(actor, Map.of(SettingKeys.STORAGE_SECRET_KEY, "  ", SettingKeys.STORAGE_REGION, ""));

        assertThat(settings.fresh().values()).containsEntry(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value")
                .doesNotContainKey(SettingKeys.STORAGE_REGION);
    }

    @Test
    void aBlankEstablishmentNameClearsTheSettingInsteadOfBeingValidated() {
        // el validador del nombre del establecimiento rechaza uno sin letra ni dígito, pero un valor en blanco nunca llega a él: por el camino real de
        // actualización borra el ajuste (como cualquier ajuste de texto que no es secreto), y la validación previa lo deja pasar
        String key = SettingKeys.PAGOPLUX_ESTABLISHMENT_NAME;
        for (String blank : new String[] {"", "  ", "\t "}) {
            settings.update(actor, Map.of(key, "Aulas Virtuales"));
            assertThat(settings.fresh().values()).as("antes de «%s»", blank).containsEntry(key, "Aulas Virtuales");

            settings.validate(key, blank);   // en blanco: sin error
            settings.update(actor, Map.of(key, blank));

            assertThat(settings.fresh().values()).as("tras «%s»", blank).doesNotContainKey(key);
        }
        // y un valor que NO está en blanco pero no tiene letra ni dígito sigue rechazado por ese camino, sin tocar lo guardado
        settings.update(actor, Map.of(key, "Aulas Virtuales"));
        assertThatThrownBy(() -> settings.update(actor, Map.of(key, "&&&"))).isInstanceOf(DomainException.class);
        assertThat(settings.fresh().values()).containsEntry(key, "Aulas Virtuales");
    }

    @Test
    void invalidValueRollsBackTheWholeUpdate() {
        assertThatThrownBy(() -> settings.update(actor, Map.of(SettingKeys.STORAGE_BUCKET, "good-bucket", SettingKeys.STORAGE_ENDPOINT, "ftp://nope")))
                .isInstanceOf(DomainException.class);
        assertThat(settings.fresh().values()).isEmpty();
    }

    @Test
    void versionAdvancesAndAuditNeverContainsValues() {
        long before = settings.fresh().version();
        settings.update(actor, Map.of(SettingKeys.STORAGE_SECRET_KEY, "super-secret-value"));

        assertThat(settings.fresh().version()).isGreaterThan(before);
        List<AuditEntry> audit = settings.recentAudit(10);
        assertThat(audit).anySatisfy(a -> {
            assertThat(a.actor()).isEqualTo(actor);
            assertThat(a.action()).isEqualTo("setting.update");
            assertThat(a.detail()).contains(SettingKeys.STORAGE_SECRET_KEY).doesNotContain("super-secret-value");
        });
    }

    @Test
    void clearRemovesAKeyAndIsAudited() {
        settings.update(actor, Map.of(SettingKeys.STORAGE_REGION, "auto"));
        settings.clear(actor, SettingKeys.STORAGE_REGION);

        assertThat(settings.fresh().values()).doesNotContainKey(SettingKeys.STORAGE_REGION);
        assertThat(settings.recentAudit(10)).anySatisfy(a -> assertThat(a.action()).isEqualTo("setting.clear"));
    }

    @Test
    void snapshotIsCachedUntilTheTtlExpires() {
        MutableClock clock = new MutableClock();
        PlatformSettingService svc = new PlatformSettingService(dataSource, cipher, new SettingsProperties("", Duration.ofSeconds(30)), clock);
        assertThat(svc.snapshot().values()).isEmpty();

        // cambio externo (otro proceso): la versión global sube y hay un valor nuevo
        jdbc.sql("insert into platform_setting(key, value_plain) values (:k, 'auto')").param("k", SettingKeys.STORAGE_REGION).update();
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();

        assertThat(svc.snapshot().values()).isEmpty();                       // dentro del TTL: caché
        clock.advance(Duration.ofSeconds(31));
        assertThat(svc.snapshot().values()).containsEntry(SettingKeys.STORAGE_REGION, "auto");   // vencido: recarga
    }

    @Test
    void undecryptableSecretIsOmittedFromSnapshotAndReportedAsSetInView() {
        byte[] otherKey = new byte[32];
        java.util.Arrays.fill(otherKey, (byte) 'z');
        byte[] foreign = SettingsCipher.of(otherKey).encrypt(SettingKeys.STORAGE_SECRET_KEY, "old-secret-value");
        jdbc.sql("insert into platform_setting(key, value_cipher) values (:k, :c)").param("k", SettingKeys.STORAGE_SECRET_KEY).param("c", foreign).update();
        jdbc.sql("insert into platform_setting(key, value_plain) values (:k, 'auto')").param("k", SettingKeys.STORAGE_REGION).update();
        jdbc.sql("update platform_setting_version set version = version + 1 where id = 1").update();

        assertThat(settings.snapshot().values()).doesNotContainKey(SettingKeys.STORAGE_SECRET_KEY).containsEntry(SettingKeys.STORAGE_REGION, "auto");
        SettingView secret = settings.view(SettingKeys.STORAGE).stream().filter(v -> v.key().equals(SettingKeys.STORAGE_SECRET_KEY)).findFirst().orElseThrow();
        assertThat(secret.set()).isTrue();
        assertThat(secret.last4()).isNull();
        assertThat(secret.value()).isNull();

        settings.update(actor, Map.of(SettingKeys.STORAGE_SECRET_KEY, "new-secret-value"));
        assertThat(settings.snapshot().values()).containsEntry(SettingKeys.STORAGE_SECRET_KEY, "new-secret-value");
    }

    @Test
    void validateChecksProposedValuesAgainstTheRegistry() {
        settings.validate(SettingKeys.STORAGE_ENDPOINT, "");
        settings.validate(SettingKeys.STORAGE_ENDPOINT, "https://abc.r2.cloudflarestorage.com");
        assertThatThrownBy(() -> settings.validate(SettingKeys.STORAGE_ENDPOINT, "http://postgres:5432")).isInstanceOf(DomainException.class);
        assertThatThrownBy(() -> settings.validate("nope", "x")).isInstanceOf(DomainException.class);
    }

    @Test
    void recentAuditClampsTheLimit() {
        assertThat(settings.recentAudit(0)).hasSizeLessThanOrEqualTo(1);
        assertThat(settings.recentAudit(10_000)).hasSizeLessThanOrEqualTo(200);
    }

    static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-10-07T12:00:00Z");
        void advance(Duration d) { now = now.plus(d); }
        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }
}
