package cloud.aulasvirtuales.lms.storage;

import java.util.List;

/**
 * Orígenes que la regla CORS del bucket debe permitir además de los de la plataforma (spec §3.8: los dominios propios verificados). Lo
 * implementa {@code tenancy}, que ya depende de {@code storage}: así «Preparar bucket» los incluye sin crear un ciclo entre módulos.
 */
public interface ExtraCorsOrigins {

    /** {@code https://host} de cada dominio propio verificado de una institución activa, ordenados. */
    List<String> origins();
}
