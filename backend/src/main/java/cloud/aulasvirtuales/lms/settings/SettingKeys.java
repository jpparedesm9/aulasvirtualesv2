package cloud.aulasvirtuales.lms.settings;

import java.util.List;

public final class SettingKeys {
    public static final String STORAGE_ENDPOINT = "storage.r2.endpoint";
    public static final String STORAGE_REGION = "storage.r2.region";
    public static final String STORAGE_BUCKET = "storage.r2.bucket";
    public static final String STORAGE_ACCESS_KEY = "storage.r2.access_key";
    public static final String STORAGE_SECRET_KEY = "storage.r2.secret_key";
    public static final String STORAGE_PUBLIC_BASE_URL = "storage.r2.public_base_url";

    public static final List<String> STORAGE = List.of(STORAGE_ENDPOINT, STORAGE_REGION, STORAGE_BUCKET,
            STORAGE_ACCESS_KEY, STORAGE_SECRET_KEY, STORAGE_PUBLIC_BASE_URL);

    // Cuotas por defecto del material de curso (bytes). La fase 2 añadirá material.default.video_bytes_limit,
    // material.default.max_video_bytes y media.bunny.{library_id,api_key,token_key,readonly_key,cdn_host}.
    public static final String MATERIAL_DEFAULT_FILE_BYTES_LIMIT = "material.default.file_bytes_limit";
    public static final String MATERIAL_DEFAULT_MAX_FILE_BYTES = "material.default.max_file_bytes";

    public static final List<String> MATERIAL_DEFAULTS = List.of(MATERIAL_DEFAULT_FILE_BYTES_LIMIT, MATERIAL_DEFAULT_MAX_FILE_BYTES);

    private SettingKeys() { }
}
