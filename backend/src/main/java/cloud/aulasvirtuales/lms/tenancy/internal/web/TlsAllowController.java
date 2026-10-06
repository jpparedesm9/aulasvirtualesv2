package cloud.aulasvirtuales.lms.tenancy.internal.web;

import cloud.aulasvirtuales.lms.tenancy.internal.domains.DomainService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Endpoint "ask" para Caddy on_demand_tls (o Cloudflare for SaaS): 200 = emitir certificado, 403 = no. */
@RestController
public class TlsAllowController {

    private final DomainService domains;
    private final String internalToken;

    public TlsAllowController(DomainService domains, @Value("${app.internal-token:}") String internalToken) {
        this.domains = domains;
        this.internalToken = internalToken;
    }

    @GetMapping("/internal/tls/allow")
    public ResponseEntity<Void> allow(@RequestParam String domain,
                                      @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        if (!internalToken.isBlank() && !tokenMatches(token)) return ResponseEntity.status(403).build();
        return domains.isTlsAllowed(domain) ? ResponseEntity.ok().build() : ResponseEntity.status(403).build();
    }

    private boolean tokenMatches(String token) {
        return token != null && MessageDigest.isEqual(internalToken.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8));
    }
}
