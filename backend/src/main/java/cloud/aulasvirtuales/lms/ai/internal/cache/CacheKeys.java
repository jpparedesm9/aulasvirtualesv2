package cloud.aulasvirtuales.lms.ai.internal.cache;

import cloud.aulasvirtuales.lms.ai.ChatMessage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Claves SHA-256 canónicas. Serialización propia (no JSON) para que no dependa del orden de un mapa ni de un ObjectMapper. */
public final class CacheKeys {
    private CacheKeys() { }

    public static byte[] chat(String modelKey, List<ChatMessage> messages, Integer maxTokens, boolean json, Map<String, Object> extraParams) {
        StringBuilder sb = new StringBuilder("chat\u0000").append(modelKey).append('\u0000')
                .append(maxTokens == null ? "" : maxTokens).append('\u0000').append(json ? 1 : 0).append('\u0000');
        appendExtras(sb, extraParams);
        sb.append('\u0000');
        for (ChatMessage m : messages) {
            sb.append(m.role().name()).append('\u0001').append(m.content().length()).append('\u0001').append(m.content()).append('\u0002');
        }
        return sha256(sb.toString());
    }

    /**
     * Incluye dimensiones y extraParams ordenados: el mismo modelo reconfigurado (p. ej. Titan de 1024 a 512) no debe servir
     * vectores cacheados con la forma anterior.
     */
    public static byte[] embedding(String modelKey, Integer dimensions, Map<String, Object> extraParams, String text) {
        StringBuilder sb = new StringBuilder("emb\u0000").append(modelKey).append('\u0000')
                .append(dimensions == null ? "" : dimensions).append('\u0000');
        appendExtras(sb, extraParams);
        return sha256(sb.append('\u0000').append(normalize(text)).toString());
    }

    private static void appendExtras(StringBuilder sb, Map<String, Object> extraParams) {
        for (Map.Entry<String, Object> e : new TreeMap<>(extraParams == null ? Map.of() : extraParams).entrySet()) {
            sb.append(e.getKey()).append('=').append(e.getValue()).append('\u0001');
        }
    }

    /** Colapsa espacios en blanco (incluidos saltos de línea) y recorta; no cambia mayúsculas ni acentos. */
    public static String normalize(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+", " ");
    }

    private static byte[] sha256(String s) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
