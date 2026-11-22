package cloud.aulasvirtuales.lms.storage;

import java.util.List;

/**
 * Interface: Storage
 *
 * Bucket administration with the current S3 configuration (DB over environment), for other modules that must not depend on
 * {@code internal}.
 */
public interface Storage {

    /**
     * Function: isConfigured
     *
     * S3 storage is configured (endpoint or credentials).
     */
    boolean isConfigured();

    /**
     * Function: prepareBucketCors
     *
     * Rewrites the bucket's CORS rule: platform domain, its subdomains and {@code extraOrigins} ({@code https://host},
     * e.g. the verified custom domains). {@code PutBucketCors} replaces the entire configuration.
     *
     * Returns:
     *
     *    {@code "specific"} or {@code "wildcard"} (the provider rejected the patterns or there are more than 100 origins).
     */
    String prepareBucketCors(List<String> extraOrigins);

    /**
     * Function: bucketCorsRuleJson
     *
     * The same rule in S3/R2's JSON format ({@code [{"AllowedOrigins":[...],...}]}), to show it in the console.
     */
    String bucketCorsRuleJson(List<String> extraOrigins);
}
