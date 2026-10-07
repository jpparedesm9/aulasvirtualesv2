package cloud.aulasvirtuales.lms.theming.internal;

import java.util.LinkedHashMap;
import java.util.Map;

public final class JsonMerge {
    private JsonMerge() { }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> deepMerge(Map<String, Object> base, Map<String, Object> overrides) {
        Map<String, Object> out = new LinkedHashMap<>(base == null ? Map.of() : base);
        if (overrides == null) return out;
        for (Map.Entry<String, Object> e : overrides.entrySet()) {
            Object current = out.get(e.getKey());
            Object incoming = e.getValue();
            if (incoming == null) {
                out.remove(e.getKey());
            } else if (current instanceof Map<?, ?> cm && incoming instanceof Map<?, ?> im) {
                out.put(e.getKey(), deepMerge((Map<String, Object>) cm, (Map<String, Object>) im));
            } else {
                out.put(e.getKey(), incoming);
            }
        }
        return out;
    }
}
