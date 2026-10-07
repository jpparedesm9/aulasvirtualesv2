package cloud.aulasvirtuales.lms.platform.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

@SpringJUnitConfig(classes = PlatformProfileConfigTest.Empty.class, initializers = ConfigDataApplicationContextInitializer.class)
@ActiveProfiles("platform")
class PlatformProfileConfigTest {

    @Configuration
    static class Empty { }

    @Autowired Environment env;

    @Test
    void secondProcessProfileDisablesFlywayAndServesThePlatformApiOnTheAdminHost() {
        assertThat(env.getProperty("spring.flyway.enabled")).isEqualTo("false");
        assertThat(env.getProperty("app.platform.admin-api-enabled")).isEqualTo("true");
        assertThat(env.getProperty("app.tenancy.platform-hosts")).isEqualTo("admin.aulasvirtuales.cloud");
        assertThat(env.getProperty("app.proxy.token")).isEmpty();
    }
}
