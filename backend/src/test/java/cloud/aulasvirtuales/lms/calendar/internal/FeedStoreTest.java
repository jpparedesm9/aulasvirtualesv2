package cloud.aulasvirtuales.lms.calendar.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.support.TestFixtures;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Enlace de suscripción: un hash por usuario (rotar lo sustituye), búsqueda por hash acotada por la RLS y {@code last_used_at} como mucho cada hora. */
class FeedStoreTest extends AbstractIntegrationTest {
    /** El hash es único en toda la base y las pruebas comparten base: uno nuevo (64 hex) por prueba. */
    private static String hash() { return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""); }
    private final String OLD = hash(), NEW = hash();

    @Autowired FeedStore store;
    @Autowired TestFixtures fixtures;
    TestFixtures.ProvisionedTenant t;

    @BeforeEach
    void seed() { t = fixtures.provision("feedst"); }

    private <T> T inTenant(Supplier<T> body) { return TenantContext.runAs(t.tenantId(), body); }

    @Test
    void replaceKeepsASingleRowWithTheLatestHash() {
        inTenant(() -> {
            UUID user = t.adminUserId();
            store.replace(user, OLD);
            store.replace(user, NEW);
            assertThat(store.userByHash(OLD)).isEmpty();
            assertThat(store.userByHash(NEW)).contains(user);
            var feed = store.find(user).orElseThrow();
            assertThat(feed.userId()).isEqualTo(user);
            assertThat(feed.createdAt()).isNotNull();
            assertThat(feed.lastUsedAt()).isNull();
            return null;
        });
    }

    @Test
    void replaceResetsLastUsedAt() {
        inTenant(() -> {
            store.replace(t.adminUserId(), OLD);
            store.touch(t.adminUserId(), Instant.parse("2026-10-20T10:00:00Z"));
            assertThat(store.find(t.adminUserId()).orElseThrow().lastUsedAt()).isNotNull();
            store.replace(t.adminUserId(), NEW);
            assertThat(store.find(t.adminUserId()).orElseThrow().lastUsedAt()).isNull();
            return null;
        });
    }

    @Test
    void anotherInstitutionDoesNotFindTheHash() {
        inTenant(() -> { store.replace(t.adminUserId(), NEW); return null; });
        var other = fixtures.provision("feedot");
        TenantContext.runAs(other.tenantId(), () -> {
            assertThat(store.userByHash(NEW)).isEmpty();
            assertThat(store.find(t.adminUserId())).isEmpty();
            return null;
        });
    }

    @Test
    void touchWritesAtMostOncePerHour() {
        inTenant(() -> {
            store.replace(t.adminUserId(), NEW);
            Instant first = Instant.parse("2026-10-20T10:00:00Z");
            store.touch(t.adminUserId(), first);
            assertThat(store.find(t.adminUserId()).orElseThrow().lastUsedAt()).isEqualTo(first);
            store.touch(t.adminUserId(), first.plusSeconds(600));        // 10 minutos después: no escribe
            assertThat(store.find(t.adminUserId()).orElseThrow().lastUsedAt()).isEqualTo(first);
            store.touch(t.adminUserId(), first.plusSeconds(2 * 3600));   // 2 horas después: sí
            assertThat(store.find(t.adminUserId()).orElseThrow().lastUsedAt()).isEqualTo(first.plusSeconds(2 * 3600));
            return null;
        });
    }

    @Test
    void deleteReportsWhetherThereWasALink() {
        inTenant(() -> {
            assertThat(store.delete(t.adminUserId())).isFalse();
            store.replace(t.adminUserId(), NEW);
            assertThat(store.delete(t.adminUserId())).isTrue();
            assertThat(store.find(t.adminUserId())).isEmpty();
            assertThat(store.userByHash(NEW)).isEmpty();
            return null;
        });
    }
}
