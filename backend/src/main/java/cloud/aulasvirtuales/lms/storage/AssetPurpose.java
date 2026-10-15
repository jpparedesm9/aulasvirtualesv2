package cloud.aulasvirtuales.lms.storage;

/** Para qué se sube un archivo: decide los tipos admitidos, el tope de tamaño y en qué cuota cuenta (COURSE_VIDEO: cuota de vídeo; SITE_IMAGE: imágenes de la portada, no cuentan en la cuota; FORUM_ATTACHMENT: adjuntos privados de la comunidad del curso, tope propio; ASSIGNMENT_SUBMISSION: archivos privados de las entregas de tareas, tope propio; EVENT_COVER: portada pública de un evento del calendario, tipos y tope de SITE_IMAGE; cuenta en la cuota de archivos junto con COURSE_MATERIAL). */
public enum AssetPurpose { BRANDING, COURSE_MATERIAL, COURSE_VIDEO, SITE_IMAGE, FORUM_ATTACHMENT, ASSIGNMENT_SUBMISSION, EVENT_COVER }
