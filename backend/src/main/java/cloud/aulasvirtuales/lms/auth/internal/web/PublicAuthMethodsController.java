package cloud.aulasvirtuales.lms.auth.internal.web;

import cloud.aulasvirtuales.lms.auth.internal.AuthMethodRegistry;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PublicAuthMethodsController {
    private final AuthMethodRegistry registry;
    public PublicAuthMethodsController(AuthMethodRegistry registry) { this.registry = registry; }

    @GetMapping("/api/public/auth-methods")
    public Map<String, List<String>> methods() { return Map.of("methods", registry.codes()); }
}
