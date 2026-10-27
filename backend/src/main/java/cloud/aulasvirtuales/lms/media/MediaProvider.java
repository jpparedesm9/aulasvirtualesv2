package cloud.aulasvirtuales.lms.media;

/**
 * Proveedor del vídeo: S3/R2 (subida directa), Bunny Stream (solo con permiso de la institución), YouTube o VIDEO_SERVICE
 * (servicio de vídeo propio, destino por defecto cuando está configurado).
 */
public enum MediaProvider { BUNNY, YOUTUBE, S3, VIDEO_SERVICE }
