package cloud.aulasvirtuales.lms.storage;

/** Para qué se sube un archivo: decide los tipos admitidos, el tope de tamaño y en qué cuota cuenta (COURSE_VIDEO: cuota de vídeo; SITE_IMAGE: imágenes de la portada, no cuentan en la cuota). */
public enum AssetPurpose { BRANDING, COURSE_MATERIAL, COURSE_VIDEO, SITE_IMAGE }
