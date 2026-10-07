package cloud.aulasvirtuales.lms.theming;

import java.util.Map;

public record ResolvedTheme(String themeCode, Map<String, Object> tokens, String logoUrl, String faviconUrl, String customCss, long version) { }
