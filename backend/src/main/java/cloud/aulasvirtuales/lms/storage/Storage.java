package cloud.aulasvirtuales.lms.storage;

import java.util.List;

/** Administración del bucket con la configuración S3 vigente (BD sobre entorno), para otros módulos que no deben depender de {@code internal}. */
public interface Storage {

    /** Hay almacenamiento S3 configurado (endpoint o credenciales). */
    boolean isConfigured();

    /**
     * Reescribe la regla CORS del bucket: dominio de la plataforma, sus subdominios y {@code extraOrigins} ({@code https://host}, p. ej. los
     * dominios propios verificados). {@code PutBucketCors} sustituye la configuración entera.
     *
     * @return {@code "specific"} o {@code "wildcard"} (el proveedor rechazó los patrones o hay más de 100 orígenes)
     */
    String prepareBucketCors(List<String> extraOrigins);

    /** La misma regla en el formato JSON de S3/R2 ({@code [{"AllowedOrigins":[...],...}]}), para mostrarla en la consola. */
    String bucketCorsRuleJson(List<String> extraOrigins);
}
