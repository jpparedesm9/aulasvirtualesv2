package cloud.aulasvirtuales.lms.media.internal.videoservice;

import java.util.List;

/** Resultado de sincronizar los orígenes permitidos del proyecto (spec §3.8): lista vigente en el servicio, tope, si hubo PUT y si la lista deseada no cupo. */
public record SyncResult(List<String> origins, int max, boolean changed, boolean overflow) { }
