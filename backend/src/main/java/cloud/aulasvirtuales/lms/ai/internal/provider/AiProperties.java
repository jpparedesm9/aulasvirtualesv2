package cloud.aulasvirtuales.lms.ai.internal.provider;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param bedrockEndpoint URL alternativa de Bedrock Runtime y Bedrock (solo tests: FakeBedrock). Vacío = la de AWS.
 * @param listenerEnabled oyente LISTEN de ai_lease (false solo si el pooler no admite LISTEN; la cola sigue con el sondeo de 1 s).
 * @param maxPermitsCap techo absoluto del semáforo local por modelo, por encima de lo que diga el catálogo.
 */
@ConfigurationProperties("app.ai")
public record AiProperties(String bedrockEndpoint, Boolean listenerEnabled, Integer maxPermitsCap) {
    public AiProperties {
        if (listenerEnabled == null) listenerEnabled = Boolean.TRUE;
        if (maxPermitsCap == null || maxPermitsCap <= 0) maxPermitsCap = 1000;
    }
}
