package cloud.aulasvirtuales.lms.support;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ProbeController {
    public record Body(@NotBlank(message = "{validation.required}") String name) { }

    @GetMapping("/api/public/probe/conflict")
    public String conflict() { throw new DomainException(ErrorCode.SLUG_TAKEN, "demo"); }

    @GetMapping("/api/public/probe/quota")
    public String quota() {
        throw new DomainException(ErrorCode.QUOTA_EXCEEDED, 1024L).withProperty("availableBytes", 1024L).withProperty("limitBytes", 4096L);
    }

    @GetMapping("/api/public/probe/busy")
    public String busy() { throw new DomainException(ErrorCode.AI_BUSY).withProperty("retryAfterSeconds", 5); }

    @GetMapping("/api/public/probe/media")
    public String media(@RequestParam String kind) {
        throw switch (kind) {
            case "config" -> new DomainException(ErrorCode.MEDIA_NOT_CONFIGURED);
            case "ready" -> new DomainException(ErrorCode.VIDEO_NOT_READY);
            default -> new DomainException(ErrorCode.MEDIA_PROVIDER_ERROR, 503);
        };
    }

    @PostMapping("/api/public/probe/validate")
    public String validate(@Valid @RequestBody Body body) { return "ok"; }

    @GetMapping("/api/public/probe/boom")
    public String boom() { throw new IllegalStateException("boom"); }

    @GetMapping("/api/public/probe/whoami")
    public String whoami() { return TenantContext.currentOrPlatform().toString(); }

    /** Autenticado por la cadena (anyRequest); además exige la capability vía seguridad de método. */
    @GetMapping("/api/probe/guarded")
    @PreAuthorize("@perm.has('users:manage')")
    public String guarded() { return "ok"; }
}
