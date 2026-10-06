package cloud.aulasvirtuales.lms.access;

import java.util.List;

public final class Capabilities {
    private Capabilities() { }
    public static final String TENANT_SETTINGS_MANAGE = "tenant:settings:manage";
    public static final String TENANT_DOMAINS_MANAGE = "tenant:domains:manage";
    public static final String TENANT_THEME_MANAGE = "tenant:theme:manage";
    public static final String USERS_VIEW = "users:view";
    public static final String USERS_MANAGE = "users:manage";
    public static final String ROLES_MANAGE = "roles:manage";
    public static final String ASSETS_UPLOAD = "assets:upload";
    public static final List<String> ALL = List.of(TENANT_SETTINGS_MANAGE, TENANT_DOMAINS_MANAGE, TENANT_THEME_MANAGE,
            USERS_VIEW, USERS_MANAGE, ROLES_MANAGE, ASSETS_UPLOAD);
}
