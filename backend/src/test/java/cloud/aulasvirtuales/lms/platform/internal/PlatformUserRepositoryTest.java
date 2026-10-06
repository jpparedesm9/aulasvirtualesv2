package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cloud.aulasvirtuales.lms.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

class PlatformUserRepositoryTest extends AbstractIntegrationTest {

    @Autowired PlatformUserRepository users;

    @Test
    void findsByEmailIgnoringCaseAndRejectsCaseInsensitiveDuplicates() {
        String local = "root" + System.nanoTime();
        users.saveAndFlush(new PlatformUser(local + "@Example.com", "hash"));

        PlatformUser found = users.findByEmailIgnoreCase(local + "@example.com").orElseThrow();
        assertThat(found.getEmail()).isEqualTo(local + "@Example.com");
        assertThat(found.getPasswordHash()).isEqualTo("hash");
        assertThat(found.isActive()).isTrue();

        assertThatThrownBy(() -> users.saveAndFlush(new PlatformUser(local + "@EXAMPLE.com", "other")))
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause()
                .hasMessageContaining("platform_user_email_idx");
    }
}
