package cloud.aulasvirtuales.lms.support;

import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The bootstrap superadmin of the test platform: the actor of the tests that change platform settings. */
public final class PlatformRoot {
    private PlatformRoot() { }

    public static UUID rootId(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'")
                .query(UUID.class).single();
    }
}
