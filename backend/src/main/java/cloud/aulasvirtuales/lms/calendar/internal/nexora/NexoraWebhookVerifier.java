package cloud.aulasvirtuales.lms.calendar.internal.nexora;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Class: NexoraWebhookVerifier
 * Verifies the {@code Nexora-Signature} header of a webhook (Nexora/docs/api.md, "Firma"): {@code t=<unix seconds>,v1=<hex>}, where
 * {@code v1} is the HMAC-SHA256 of {@code t + "." + body} keyed with the TEXT of the webhook secret (not base64-decoded), over the raw
 * bytes received. A {@code t} more than 300 s away from the clock (past or future) is rejected, so a captured notice cannot be replayed
 * later. The comparison runs in constant time. With no secret stored ("Conectar" not run) nothing verifies. It never logs the body, the
 * header or the secret.
 */
@Component
public class NexoraWebhookVerifier {

    /** Maximum distance between {@code t} and the clock, in seconds. */
    static final long TOLERANCE_SECONDS = 300;
    /** Exactly Nexora's format; at most 12 digits so that the number always fits in a long. */
    private static final Pattern HEADER = Pattern.compile("^t=(\\d{1,12}),v1=([0-9a-f]{64})$");

    private final NexoraConfigProvider config;
    private final Clock clock;

    @Autowired
    public NexoraWebhookVerifier(NexoraConfigProvider config) {
        this(config, Clock.systemUTC());
    }

    /**
     * Function: NexoraWebhookVerifier
     * For tests: an injectable clock.
     */
    NexoraWebhookVerifier(NexoraConfigProvider config, Clock clock) {
        this.config = config;
        this.clock = clock;
    }

    /**
     * Function: verify
     * Checks a notice's signature against the current webhook secret.
     *
     * Parameters:
     * body - Raw bytes of the body as they arrived (never the reserialized JSON).
     * signatureHeader - Value of the {@code Nexora-Signature} header.
     *
     * Returns:
     * True only when the header is well formed, its {@code t} is within 300 s of now and the HMAC matches; false otherwise, also when no
     * secret is configured.
     */
    public boolean verify(byte[] body, String signatureHeader) {
        if (body == null || signatureHeader == null) return false;
        Matcher m = HEADER.matcher(signatureHeader);
        if (!m.matches()) return false;
        long t = Long.parseLong(m.group(1));
        if (Math.abs(clock.instant().getEpochSecond() - t) > TOLERANCE_SECONDS) return false;
        String secret = config.current().webhookSecret();
        if (secret.isEmpty()) return false;
        byte[] expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((m.group(1) + ".").getBytes(StandardCharsets.UTF_8));
            expected = mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            return false;
        }
        return MessageDigest.isEqual(expected, HexFormat.of().parseHex(m.group(2)));
    }
}
