package cloud.aulasvirtuales.lms.storage;

/** Para qué se sube un archivo: decide los tipos admitidos, el tope de tamaño y en qué cuota cuenta (COURSE_VIDEO: cuota de vídeo; SITE_IMAGE: imágenes de la portada, no cuentan en la cuota; FORUM_ATTACHMENT: adjuntos privados de la comunidad del curso, tope propio). */
public enum AssetPurpose { BRANDING, COURSE_MATERIAL, COURSE_VIDEO, SITE_IMAGE, FORUM_ATTACHMENT }
