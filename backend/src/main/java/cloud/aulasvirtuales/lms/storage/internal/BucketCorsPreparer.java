package cloud.aulasvirtuales.lms.storage.internal;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CORSConfiguration;
import software.amazon.awssdk.services.s3.model.CORSRule;
import software.amazon.awssdk.services.s3.model.PutBucketCorsRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * CORS para que los navegadores puedan hacer PUT prefirmado y GET de assets desde el dominio de la plataforma, sus subdominios y los dominios
 * propios verificados de las instituciones (spec §3.8).
 */
@Component
public class BucketCorsPreparer {

    /** R2 admite hasta 100 orígenes por regla: por encima se cae a {@code *}. */
    static final int MAX_ORIGINS = 100;
    private static final List<String> METHODS = List.of("PUT", "GET", "HEAD");
    private static final int MAX_AGE_SECONDS = 3600;

    /**
     * @param extraOrigins {@code https://host} adicionales (p. ej. dominios propios verificados), tras los de la plataforma y sin duplicados
     * @return "specific" si se aplicaron los orígenes; "wildcard" si el servicio rechazó los patrones (HTTP 400) o no caben, y se usó "*".
     */
    public String prepare(S3Client s3, String bucket, String baseDomain, List<String> extraOrigins) {
        List<String> origins = origins(baseDomain, extraOrigins);
        if (origins.size() > MAX_ORIGINS) {
            put(s3, bucket, List.of("*"));
            return "wildcard";
        }
        try {
            put(s3, bucket, origins);
            return "specific";
        } catch (S3Exception e) {
            if (e.statusCode() != 400) throw e;
            put(s3, bucket, List.of("*"));
            return "wildcard";
        }
    }

    /** {@code https://<base>}, {@code https://*.<base>} y después {@code extraOrigins} (sin repetir), en ese orden. */
    static List<String> origins(String baseDomain, List<String> extraOrigins) {
        Set<String> out = new LinkedHashSet<>();
        out.add("https://" + baseDomain);
        out.add("https://*." + baseDomain);
        if (extraOrigins != null) extraOrigins.stream().filter(o -> o != null && !o.isBlank()).forEach(out::add);
        return new ArrayList<>(out);
    }

    /** La regla que escribe {@link #prepare} con orígenes específicos, en el formato JSON de S3/R2. */
    static String ruleJson(String baseDomain, List<String> extraOrigins) {
        return "[{\"AllowedOrigins\":" + jsonArray(origins(baseDomain, extraOrigins)) + ",\"AllowedMethods\":" + jsonArray(METHODS)
                + ",\"AllowedHeaders\":[\"*\"],\"ExposeHeaders\":[\"ETag\"],\"MaxAgeSeconds\":" + MAX_AGE_SECONDS + "}]";
    }

    private static String jsonArray(List<String> values) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) b.append(',');
            b.append('"').append(values.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return b.append(']').toString();
    }

    private static void put(S3Client s3, String bucket, List<String> origins) {
        CORSRule rule = CORSRule.builder().allowedOrigins(origins).allowedMethods(METHODS).allowedHeaders("*")
                .exposeHeaders("ETag").maxAgeSeconds(MAX_AGE_SECONDS).build();
        s3.putBucketCors(PutBucketCorsRequest.builder().bucket(bucket).corsConfiguration(CORSConfiguration.builder().corsRules(rule).build()).build());
    }
}
