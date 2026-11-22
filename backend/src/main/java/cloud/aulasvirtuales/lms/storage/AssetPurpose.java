package cloud.aulasvirtuales.lms.storage;

/**
 * Enum: AssetPurpose
 *
 * Para qué se sube un archivo: decide los tipos admitidos, el tope de tamaño y en qué cuota cuenta.
 *
 * Valores con regla propia:
 *
 *    COURSE_VIDEO - Cuota de vídeo.
 *    SITE_IMAGE - Imágenes de la portada; no cuentan en la cuota.
 *    FORUM_ATTACHMENT - Adjuntos privados de la comunidad del curso, tope propio.
 *    ASSIGNMENT_SUBMISSION - Archivos privados de las entregas de tareas, tope propio.
 *    EVENT_COVER - Portada pública de un evento del calendario; tipos y tope de SITE_IMAGE; cuenta en la cuota de archivos junto
 *    con COURSE_MATERIAL.
 *    CERTIFICATE - PDF de un certificado emitido; lo genera el servidor ({@link Assets#store}), siempre privado, solo
 *    application/pdf, máximo 5 MB y no cuenta en la cuota.
 *    QUIZ_IMAGE - Imágenes de las preguntas de un cuestionario; solo raster sin SVG; tope y cuota de COURSE_MATERIAL.
 *    SCORM_PACKAGE - El .zip de un paquete SCORM; siempre privado, solo application/zip o application/x-zip-compressed, nunca en
 *    línea, tope de COURSE_MATERIAL. Se conserva para reprocesarlo y para que viaje en un respaldo con archivos; lo descomprimido
 *    vive aparte, bajo {@code t/<tenant>/scorm/<packageId>/}.
 */
public enum AssetPurpose { BRANDING, COURSE_MATERIAL, COURSE_VIDEO, SITE_IMAGE, FORUM_ATTACHMENT, ASSIGNMENT_SUBMISSION, EVENT_COVER, CERTIFICATE, QUIZ_IMAGE, SCORM_PACKAGE }
