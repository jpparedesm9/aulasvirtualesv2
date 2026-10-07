package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Configuración efectiva de almacenamiento: lo guardado en el portal (BD) gana, clave a clave, sobre el entorno. */
@Component
public class StorageConfigProvider {

    private static final Logger log = LoggerFactory.getLogger(StorageConfigProvider.class);
    private static final long WARN_EVERY_MS = 60_000;

    private final AtomicLong lastWarn = new AtomicLong();
    private final StorageProperties env;
    private final PlatformSettings settings;

    public StorageConfigProvider(StorageProperties env, PlatformSettings settings) {
        this.env = env;
        this.settings = settings;
    }

    public StorageProperties current() {
        try {
            return merge(env, settings.snapshot().values());
        } catch (RuntimeException e) {
            long now = System.currentTimeMillis();
            long last = lastWarn.get();
            if (now - last >= WARN_EVERY_MS && lastWarn.compareAndSet(last, now)) {
                log.warn("No se pudieron leer los ajustes de plataforma ({}): se usa la configuración de entorno", e.getClass().getSimpleName());
            }
            return merge(env, Map.of());
        }
    }

    static StorageProperties merge(StorageProperties env, Map<String, String> db) {
        return new StorageProperties(
                pick(db, SettingKeys.STORAGE_ENDPOINT, env.endpoint()),
                pick(db, SettingKeys.STORAGE_REGION, env.region()),
                pick(db, SettingKeys.STORAGE_BUCKET, env.bucket()),
                pick(db, SettingKeys.STORAGE_ACCESS_KEY, env.accessKey()),
                pick(db, SettingKeys.STORAGE_SECRET_KEY, env.secretKey()),
                env.pathStyle(),
                pick(db, SettingKeys.STORAGE_PUBLIC_BASE_URL, env.publicBaseUrl()),
                env.maxUploadBytes(),
                env.conditionalPut());
    }

    private static String pick(Map<String, String> db, String key, String fallback) {
        String v = db.get(key);
        if (v != null && !v.isBlank()) return v;
        return fallback == null ? "" : fallback;
    }
}
