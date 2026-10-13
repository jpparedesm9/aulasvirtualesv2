package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import cloud.aulasvirtuales.lms.shared.security.PasswordHasher;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

class PlatformAccountServiceTest extends AbstractIntegrationTest {

    @Autowired PlatformAccountService service;
    @Autowired PlatformUserRepository users;
    @Autowired PasswordHasher hasher;
    @Autowired JdbcClient jdbc;
    @Autowired PlatformProperties props;

    private static final String ADDR = "127.0.0.1";

    private String email() { return "pa" + System.nanoTime() + "@example.com"; }

    @Test
    void bootstrapAdminIsCreatedAtStartupAndIsIdempotent() {
        long before = users.count();
        assertThat(before).isGreaterThanOrEqualTo(1);
        assertThat(users.findByEmailIgnoreCase(props.bootstrapAdminEmail())).isPresent();

        service.ensureBootstrapAdmin("otro@example.com", "OtraClave123");   // ya hay usuarios → no-op
        assertThat(users.count()).isEqualTo(before);
        assertThat(service.authenticate(props.bootstrapAdminEmail(), props.bootstrapAdminPassword(), ADDR)).isPresent();
    }

    @Test
    void authenticateMatchesMismatchesAndRejectsNulls() {
        String email = email();
        users.saveAndFlush(new PlatformUser(email, hasher.hash("Clave12345")));
        assertThat(service.authenticate(email.toUpperCase(), "Clave12345", ADDR)).get().extracting("email").isEqualTo(email);
        assertThat(service.authenticate(email, "incorrecta", ADDR)).isEmpty();
        assertThat(service.authenticate(null, "Clave12345", ADDR)).isEmpty();
        assertThat(service.authenticate(email, null, ADDR)).isEmpty();
    }

    @Test
    void inactiveAccountsDoNotAuthenticateNorResolveById() {
        String email = email();
        PlatformUser u = users.saveAndFlush(new PlatformUser(email, hasher.hash("Clave12345")));
        assertThat(service.findById(u.getId())).isPresent();
        jdbc.sql("update platform_user set active = false where id = :id").param("id", u.getId()).update();

        assertThat(service.authenticate(email, "Clave12345", ADDR)).isEmpty();
        assertThat(service.findById(u.getId())).isEmpty();
        assertThat(service.findById(UUID.randomUUID())).isEmpty();
    }

    @Test
    void legacyBcryptHashIsUpgradedToArgon2AfterSuccessfulLogin() {
        String email = email();
        PlatformUser u = users.saveAndFlush(new PlatformUser(email, "{bcrypt}" + new BCryptPasswordEncoder().encode("Clave12345")));

        assertThat(service.authenticate(email, "Clave12345", ADDR)).isPresent();

        assertThat(users.findById(u.getId()).orElseThrow().getPasswordHash()).startsWith("{argon2}");
        assertThat(service.authenticate(email, "Clave12345", ADDR)).isPresent();
    }
}
