package cloud.aulasvirtuales.lms.ai.internal.web;

import cloud.aulasvirtuales.lms.ai.AiProvider;
import cloud.aulasvirtuales.lms.ai.ChatMessage;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiCatalog;
import cloud.aulasvirtuales.lms.ai.internal.catalog.AiModelSpec;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfig;
import cloud.aulasvirtuales.lms.ai.internal.config.AiConfigProvider;
import cloud.aulasvirtuales.lms.ai.internal.provider.AiProviders;
import cloud.aulasvirtuales.lms.ai.internal.provider.ChatParams;
import cloud.aulasvirtuales.lms.ai.internal.provider.ProviderChat;
import cloud.aulasvirtuales.lms.ai.internal.provider.ProviderException;
import cloud.aulasvirtuales.lms.ai.internal.web.AiDtos.ModelTestResult;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** «Probar» un modelo: una llamada real mínima sin cupo ni caché ni ai_call (sí last_test_* y auditoría). Nunca cambia `active`. */
@Component
public class AiModelProbe {

    private final AiConfigProvider config;
    private final AiProviders providers;
    private final AiCatalog catalog;
    private final ObjectMapper json;

    public AiModelProbe(AiConfigProvider config, AiProviders providers, AiCatalog catalog, ObjectMapper json) {
        this.config = config;
        this.providers = providers;
        this.catalog = catalog;
        this.json = json;
    }

    public ModelTestResult test(AiModelSpec m) {
        AiConfig cfg = config.current();
        if (!cfg.isConfigured(m.provider())) {
            return new ModelTestResult(false, "Faltan credenciales de " + AiProviderProbe.label(m.provider()) + ": configúralas en Proveedores", 0, 0, 0, null);
        }
        long t0 = System.nanoTime();
        ModelTestResult r;
        try {
            r = m.kind() == AiModelSpec.Kind.EMBEDDING ? embedding(cfg, m, t0) : chat(cfg, m, t0);
        } catch (ProviderException e) {
            r = new ModelTestResult(false, AiProviderProbe.describe(m.provider(), e) + (e.status() == 404 || e.status() == 400
                    ? " — revisa el id del modelo" + (m.provider() == AiProvider.BEDROCK ? " (en Bedrock puede necesitar el prefijo del perfil de inferencia, p. ej. us.)" : "") : ""), ms(t0), 0, 0, null);
        } catch (RuntimeException e) {
            r = new ModelTestResult(false, "Fallo inesperado: " + e.getClass().getSimpleName(), ms(t0), 0, 0, null);
        }
        catalog.recordTest(m.id(), r.ok(), (int) Math.min(Integer.MAX_VALUE, r.elapsedMs()));
        return r;
    }

    private ModelTestResult chat(AiConfig cfg, AiModelSpec m, long t0) {
        ProviderChat c = providers.chat(m.provider()).chat(cfg, m, List.of(ChatMessage.user("Responde solo con la palabra OK.")), new ChatParams(8, 0.0, false));
        if (c.content() == null || c.content().isBlank()) return new ModelTestResult(false, "El modelo respondió vacío", ms(t0), c.promptTokens(), c.completionTokens(), null);
        Boolean jsonHonored = null;
        if (m.supportsJson()) {
            ProviderChat j = providers.chat(m.provider()).chat(cfg, m,
                    List.of(ChatMessage.user("Devuelve un objeto JSON con la clave \"ok\" en true.")), new ChatParams(32, 0.0, true));
            jsonHonored = isJsonObject(j.content());
        }
        return new ModelTestResult(true, "Respondió «" + c.content().strip().substring(0, Math.min(40, c.content().strip().length())) + "»",
                ms(t0), c.promptTokens(), c.completionTokens(), jsonHonored);
    }

    private ModelTestResult embedding(AiConfig cfg, AiModelSpec m, long t0) {
        List<float[]> v = providers.embedding(m.provider()).embed(cfg, m, List.of("hola"));
        int dims = v.isEmpty() ? 0 : v.get(0).length;
        boolean ok = dims > 0 && (m.dimensions() == null || m.dimensions() == dims);
        String msg = ok ? "Vector de " + dims + " dimensiones" : "El modelo devolvió " + dims + " dimensiones y el catálogo dice " + m.dimensions();
        return new ModelTestResult(ok, msg, ms(t0), 0, 0, null);
    }

    private boolean isJsonObject(String s) {
        try {
            return s != null && json.readTree(s.strip()).isObject();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static long ms(long t0) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0); }
}
