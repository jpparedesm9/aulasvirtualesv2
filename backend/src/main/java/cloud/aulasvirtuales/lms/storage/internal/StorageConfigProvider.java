package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.settings.SettingKeys;
import cloud.aulasvirtuales.lms.settings.SettingView;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Class: StorageConfigProvider
 *
 * Effective storage configuration: what is saved in the portal (DB) wins, key by key, over the environment.
 */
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

    /**
     * Function: preview
     *
     * The effective configuration that {@link #current()} would return right after {@code PlatformSettings.update} stored
     * {@code changes}, without storing anything: a non-blank value replaces the stored one, a blank secret keeps it, a blank
     * non-secret deletes it (the environment's value applies) and an absent key keeps it. Secrecy comes from the settings API.
     *
     * Parameters:
     *
     *    changes - Setting key to proposed value (e.g. from the storage form).
     *
     * Returns:
     *
     *    The configuration the save would leave in force.
     */
    public StorageProperties preview(Map<String, String> changes) {
        Map<String, String> db = new HashMap<>(settings.fresh().values());
        Set<String> secrets = changes.isEmpty() ? Set.of() : settings.view(changes.keySet()).stream()
                .filter(SettingView::secret).map(SettingView::key).collect(Collectors.toSet());
        changes.forEach((key, value) -> {
            if (value == null) return;
            String v = value.trim();
            if (!v.isEmpty()) db.put(key, v);
            else if (!secrets.contains(key)) db.remove(key);
        });
        return merge(env, db);
    }

    static StorageProperties merge(StorageProperties env, Map<String, String> db) {
        return new StorageProperties(
                pick(db, SettingKeys.STORAGE_ENDPOINT, env.endpoint()),
                pick(db, SettingKeys.STORAGE_REGION, env.region()),
                pick(db, SettingKeys.STORAGE_BUCKET, env.bucket()),
                pick(db, SettingKeys.STORAGE_ACCESS_KEY, env.accessKey()),
                pick(db, SettingKeys.STORAGE_SECRET_KEY, env.secretKey()),
                onOff(db, SettingKeys.STORAGE_PATH_STYLE, env.pathStyle()),
                pick(db, SettingKeys.STORAGE_PUBLIC_BASE_URL, env.publicBaseUrl()),
                env.maxUploadBytes(),
                onOff(db, SettingKeys.STORAGE_CONDITIONAL_PUT, env.conditionalPut()));
    }

    private static String pick(Map<String, String> db, String key, String fallback) {
        String v = db.get(key);
        if (v != null && !v.isBlank()) return v;
        return fallback == null ? "" : fallback;
    }

    /**
     * Function: onOff
     *
     * A portal switch: "on" or "off" wins; anything else (absent included) keeps the environment's value.
     */
    private static boolean onOff(Map<String, String> db, String key, boolean fallback) {
        String v = db.get(key);
        if ("on".equals(v)) return true;
        if ("off".equals(v)) return false;
        return fallback;
    }
}
