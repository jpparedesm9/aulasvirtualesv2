package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.time.Instant;

/**
 * Última sincronización de orígenes (en memoria, por proceso): número de orígenes registrados, tope del proyecto, si la lista deseada no cupo
 * y si el intento falló (entonces {@code count}/{@code max}/{@code overflow} son los del último éxito, o 0/50/false).
 */
public record LastSync(int count, int max, boolean overflow, boolean failed, Instant at) { }
