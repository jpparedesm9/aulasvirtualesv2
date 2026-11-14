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

    /** Vídeo subido directo a S3 (ADR-0028): solo contenedores que los navegadores reproducen de forma nativa. */
    static final Set<String> COURSE_VIDEO = Set.of("video/mp4", "video/webm");

    /** Imágenes de la portada: formatos raster sin ejecución (sin SVG). Tope de {@link #SITE_IMAGE_MAX_BYTES}. */
    static final Set<String> SITE_IMAGE = Set.of("image/jpeg", "image/png", "image/webp", "image/avif");
    static final long SITE_IMAGE_MAX_BYTES = 5L * 1024 * 1024;

    /** Adjuntos de la comunidad del curso: imágenes raster, PDF y texto plano; sin SVG, HTML ni vídeo. */
    static final Set<String> FORUM_ATTACHMENT = Set.of("image/png", "image/jpeg", "image/webp", "image/gif",
            "application/pdf", "text/plain");

    /** Archivos de las entregas de tareas: los del material salvo SVG (imagen que ejecuta contenido); sin vídeo. */
    static final Set<String> ASSIGNMENT_SUBMISSION = COURSE_MATERIAL.stream().filter(t -> !t.equals("image/svg+xml"))
            .collect(java.util.stream.Collectors.toUnmodifiableSet());

    /** Imágenes de las preguntas de un cuestionario: solo raster, sin SVG (ejecuta contenido) ni otros tipos. */
    static final Set<String> QUIZ_IMAGE = Set.of("image/jpeg", "image/png", "image/gif", "image/webp", "image/avif");

    /** El .zip de un paquete SCORM: solo zip. Nunca se sirve en línea (ninguno de los dos tipos está en {@link #INLINE_SAFE}). */
    static final Set<String> SCORM_PACKAGE = Set.of("application/zip", "application/x-zip-compressed");

    /** PDF de un certificado emitido: lo genera el servidor, solo PDF y como mucho {@link #CERTIFICATE_MAX_BYTES}. */
    static final Set<String> CERTIFICATE = Set.of("application/pdf");
    static final long CERTIFICATE_MAX_BYTES = 5L * 1024 * 1024;

    /** Tipos que el navegador puede mostrar sin ejecutar nada. SVG y HTML quedan fuera: siempre `attachment`. */
    static final Set<String> INLINE_SAFE = Set.of("application/pdf", "image/png", "image/jpeg", "image/gif", "image/webp",
            "text/plain", "audio/mpeg", "audio/mp4", "audio/ogg", "audio/wav", "audio/webm", "video/mp4", "video/webm");

    private AssetTypePolicy() { }

    static String normalize(String contentType) {
        if (contentType == null) return "";
        int semi = contentType.indexOf(';');
        return (semi < 0 ? contentType : contentType.substring(0, semi)).trim().toLowerCase(Locale.ROOT);
    }

    static boolean allows(AssetPurpose purpose, String contentType) {
        String t = normalize(contentType);
        Set<String> allowed = switch (purpose) {
            case BRANDING -> BRANDING;
            case COURSE_MATERIAL -> COURSE_MATERIAL;
            case COURSE_VIDEO -> COURSE_VIDEO;
            case SITE_IMAGE, EVENT_COVER -> SITE_IMAGE;
            case FORUM_ATTACHMENT -> FORUM_ATTACHMENT;
            case ASSIGNMENT_SUBMISSION -> ASSIGNMENT_SUBMISSION;
            case CERTIFICATE -> CERTIFICATE;
            case QUIZ_IMAGE -> QUIZ_IMAGE;
            case SCORM_PACKAGE -> SCORM_PACKAGE;
        };
        return !t.isEmpty() && allowed.contains(t);
    }

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};

    /** ¿Los bytes son del tipo declarado? Solo se comprueba el PDF (su cabecera {@code %PDF-}); el resto de tipos se acepta tal cual. */
    static boolean contentMatches(String contentType, byte[] content) {
        if (!"application/pdf".equals(normalize(contentType))) return true;
        return content.length >= PDF_MAGIC.length && java.util.Arrays.equals(content, 0, PDF_MAGIC.length, PDF_MAGIC, 0, PDF_MAGIC.length);
    }

    static boolean isInlineSafe(String contentType) {
        return INLINE_SAFE.contains(normalize(contentType));
    }

    static String contentDisposition(boolean inline, String filename) {
        String safe = filename == null || filename.isBlank() ? "archivo" : filename.replaceAll("[^A-Za-z0-9._-]", "_");
        return (inline ? "inline" : "attachment") + "; filename=\"" + safe + "\"";
    }
}
