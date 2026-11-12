package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import cloud.aulasvirtuales.lms.auth.internal.sso.SsoService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Regreso central del proveedor, en el dominio principal (contexto de plataforma; en un host de institución, 404). Lo llama el
 * Worker público desde {@code /sso/callback/{provider}} y responde 302 a {@code redirect}; si es nulo (state desconocido o usado),
 * a la portada con el aviso genérico.
 */
@RestController
public class SsoCallbackController {

    public record CallbackRequest(String provider, String code, String state, String error) { }

    public record CallbackResponse(String redirect) { }

    private final SsoService sso;

    public SsoCallbackController(SsoService sso) { this.sso = sso; }

    @PostMapping("/api/public/sso/callback")
    public CallbackResponse callback(@RequestBody CallbackRequest body) {
        return new CallbackResponse(sso.callback(body.provider(), body.state(), body.code(), body.error()));
    }
}
