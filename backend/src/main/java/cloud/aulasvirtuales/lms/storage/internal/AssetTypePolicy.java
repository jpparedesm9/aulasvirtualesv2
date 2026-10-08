package cloud.aulasvirtuales.lms.storage.internal;

import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import java.util.Locale;
import java.util.Set;

/** Tipos admitidos por propósito y cómo se sirve cada tipo (spec de material §4 y §9). */
final class AssetTypePolicy {

    static final Set<String> BRANDING = Set.of("image/png", "image/jpeg", "image/svg+xml", "image/webp", "image/x-icon",
            "image/vnd.microsoft.icon", "application/pdf");

    static final Set<String> COURSE_MATERIAL = Set.of(
            "application/pdf",
            "application/msword", "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint", "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.oasis.opendocument.text", "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.oasis.opendocument.presentation",
            "text/plain", "text/csv", "text/markdown",
            "application/zip", "application/x-zip-compressed",
            "audio/mpeg", "audio/mp4", "audio/ogg", "audio/wav", "audio/webm",
            "image/png", "image/jpeg", "image/gif", "image/webp", "image/svg+xml");

    /** Tipos que el navegador puede mostrar sin ejecutar nada. SVG y HTML quedan fuera: siempre `attachment`. */
    static final Set<String> INLINE_SAFE = Set.of("application/pdf", "image/png", "image/jpeg", "image/gif", "image/webp",
            "text/plain", "audio/mpeg", "audio/mp4", "audio/ogg", "audio/wav", "audio/webm");

    private AssetTypePolicy() { }

    static String normalize(String contentType) {
        if (contentType == null) return "";
        int semi = contentType.indexOf(';');
        return (semi < 0 ? contentType : contentType.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
    }

    static boolean allows(AssetPurpose purpose, String contentType) {
        String t = normalize(contentType);
        return !t.isEmpty() && (purpose == AssetPurpose.COURSE_MATERIAL ? COURSE_MATERIAL : BRANDING).contains(t);
    }

    static boolean isInlineSafe(String contentType) {
        return INLINE_SAFE.contains(normalize(contentType));
    }

    static String contentDisposition(boolean inline, String filename) {
        String safe = filename == null || filename.isBlank() ? "archivo" : filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return (inline ? "inline" : "attachment") + "; filename=\"" + safe + "\"";
    }
}
