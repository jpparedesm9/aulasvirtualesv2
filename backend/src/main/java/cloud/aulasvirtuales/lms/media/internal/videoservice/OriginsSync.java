package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.util.List;
import java.util.Optional;

/** Sincronización de los orígenes permitidos del proyecto del servicio de vídeo (spec §3.8). HTTP bloqueante: fuera de toda transacción. */
public interface OriginsSync {

    /**
     * {@code GET /v1/allowed-origins} y, si la lista normalizada difiere de la deseada, {@code PUT}. Sin el servicio configurado →
     * {@code MEDIA_NOT_CONFIGURED}; un fallo del servicio se propaga como {@link com.kiwikoders.video.VideoServiceException} (y queda en {@link #lastSync()}).
     */
    SyncResult sync();

    /** Lista que AV registra: {@code https://*.<base>} primero, luego {@code https://<dominio propio verificado>} ordenados; como mucho 50. */
    List<String> desired();

    /**
     * Tamaño de la lista deseada SIN tope, leído de la BD (no depende de que este proceso haya sincronizado): si supera el {@code max} del
     * proyecto, la consola lo muestra en rojo aunque la sincronización periódica corra en otro proceso ({@code app}).
     */
    int desiredTotal();

    /** Resultado de la última sincronización en este proceso; vacío si aún no hubo ninguna. */
    Optional<LastSync> lastSync();

    /** Regla CORS del bucket (formato S3/R2) con los dominios propios verificados (spec §10.1). */
    String corsRuleJson();

    /** Lista deseada (con tope), su tamaño sin tope y la regla CORS, de una sola lectura de los dominios propios (vista de la consola). */
    record Preview(List<String> desired, int desiredTotal, String corsRuleJson) { }

    default Preview preview() {
        return new Preview(desired(), desiredTotal(), corsRuleJson());
    }
}
