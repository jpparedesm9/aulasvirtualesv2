package cloud.aulasvirtuales.lms.ai.internal.web;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.provider.AiProviders;
import cloud.aulasvirtuales.lms.ai.internal.provider.ProviderException;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.TestResult;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/** «Probar conexión»: lista modelos con las credenciales propuestas. Nunca guarda ni lanza. */
@Component
public class AiProviderProbe {

    private final AiProviders providers;

    public AiProviderProbe(AiProviders providers) { this.providers = providers; }

    public TestResult test(AiProvider p, AiConfig cfg) {
        long t0 = System.nanoTime();
        if (!cfg.isConfigured(p)) return new TestResult(false, "config", "Faltan credenciales de " + label(p), 0);
        try {
            List<String> models = switch (p) {
                case BEDROCK -> providers.bedrock().listModels(cfg);
                case DEEPINFRA -> providers.deepInfra().listModels(cfg);
                case ANTHROPIC -> providers.anthropic().listModels(cfg);
            };
            return new TestResult(true, "done", "Conexión correcta (" + models.size() + " modelos visibles)", ms(t0));
        } catch (ProviderException e) {
            return new TestResult(false, "list-models", describe(p, e), ms(t0));
        } catch (RuntimeException e) {
            // p. ej. región inválida: solo la clase, nunca el mensaje (podría arrastrar credenciales)
            return new TestResult(false, "list-models", "Fallo inesperado: " + e.getClass().getSimpleName(), ms(t0));
        }
    }

    static String describe(AiProvider p, ProviderException e) {
        return switch (e.status()) {
            case 401, 403 -> shortName(p) + " rechazó las credenciales (HTTP " + e.status() + ")";
            case 0 -> "No se pudo conectar con " + shortName(p) + ": " + e.getMessage();
            default -> shortName(p) + " respondió HTTP " + e.status();
        };
    }

    static String label(AiProvider p) {
        return switch (p) {
            case BEDROCK -> "Amazon Bedrock";
            case DEEPINFRA -> "DeepInfra";
            case ANTHROPIC -> "Anthropic (Claude)";
        };
    }

    /** Nombre corto para frases («Anthropic rechazó…»); el rótulo de la pantalla es {@link #label}. */
    private static String shortName(AiProvider p) { return p == AiProvider.ANTHROPIC ? "Anthropic" : label(p); }

    private static long ms(long t0) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0); }
}
