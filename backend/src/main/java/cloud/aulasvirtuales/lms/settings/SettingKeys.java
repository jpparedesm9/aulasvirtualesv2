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

    private SettingKeys() { }
}
