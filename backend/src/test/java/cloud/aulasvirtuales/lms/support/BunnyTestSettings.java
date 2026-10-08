package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Configura Bunny (apuntando a FakeBunny) como lo haría el superadministrador, y lo borra después del test. */
public final class BunnyTestSettings {
    private BunnyTestSettings() { }

    public static UUID rootId(DataSource dataSource) {
        return JdbcClient.create(dataSource).sql("select id from platform_user where lower(email) = 'root@aulasvirtuales.cloud'")
                .query(UUID.class).single();
    }

    public static void configure(PlatformSettings settings, UUID actor) {
        settings.update(actor, Map.of(
                SettingKeys.BUNNY_LIBRARY_ID, FakeBunny.LIBRARY_ID,
                SettingKeys.BUNNY_API_KEY, FakeBunny.API_KEY,
                SettingKeys.BUNNY_TOKEN_KEY, FakeBunny.TOKEN_KEY,
                SettingKeys.BUNNY_READONLY_KEY, FakeBunny.READONLY_KEY,
                SettingKeys.BUNNY_CDN_HOST, FakeBunny.CDN_HOST));
    }

    public static void clear(PlatformSettings settings, UUID actor) {
        for (String k : SettingKeys.BUNNY) settings.clear(actor, k);
    }
}
