package cloud.aulasvirtuales.lms.platform.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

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
        log.info("Platform bootstrap checked (admin email configured: {})", configured);
    }
}
