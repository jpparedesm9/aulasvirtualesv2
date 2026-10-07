package cloud.aulasvirtuales.lms.platform.internal;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@ConditionalOnProperty(name = "app.platform.admin-api-enabled", havingValue = "true", matchIfMissing = true)
@Component
public class PlatformBootstrap implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(PlatformBootstrap.class);
    private final PlatformAccountService accounts;
    private final PlatformProperties props;

    public PlatformBootstrap(PlatformAccountService accounts, PlatformProperties props) {
        this.accounts = accounts;
        this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        accounts.ensureBootstrapAdmin(props.bootstrapAdminEmail(), props.bootstrapAdminPassword());
        boolean configured = props.bootstrapAdminEmail() != null && !props.bootstrapAdminEmail().isBlank();
        if (configured && (props.bootstrapAdminPassword() == null || props.bootstrapAdminPassword().isBlank())) {
            log.warn("app.platform.bootstrap-admin-email is set but bootstrap-admin-password is blank: no platform admin created");
        }
        log.info("Platform bootstrap checked (admin email configured: {})", configured);
    }
}
