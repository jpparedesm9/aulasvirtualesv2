package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.internal.JwtKeys;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class JwksController {
    private final JwtKeys keys;
    public JwksController(JwtKeys keys) { this.keys = keys; }

    @GetMapping("/.well-known/jwks.json")
    public Map<String, Object> jwks() { return keys.jwks(); }
}
