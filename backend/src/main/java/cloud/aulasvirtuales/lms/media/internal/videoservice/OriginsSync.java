package cloud.aulasvirtuales.lms.media.internal.videoservice;

/** Sincronización de los orígenes permitidos del proyecto del servicio de vídeo (spec §3.8). HTTP bloqueante: fuera de toda transacción. */
public interface OriginsSync {

    SyncResult sync();
}
