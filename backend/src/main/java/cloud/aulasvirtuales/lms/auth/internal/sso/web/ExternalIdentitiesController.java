package cloud.aulasvirtuales.lms.auth.internal.sso.web;

import cloud.aulasvirtuales.lms.auth.internal.sso.domain.ExternalIdentity;
import cloud.aulasvirtuales.lms.auth.internal.sso.repo.ExternalIdentityRepository;
import cloud.aulasvirtuales.lms.identity.UserAccounts;
import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Vínculos de una cuenta con Google y Microsoft, visibles y quitables: el administrador ({@code users:manage}) sobre cualquier
 * cuenta de la institución y cada persona sobre la suya. Quitar un vínculo no toca la contraseña ni la sesión; el siguiente ingreso
 * con el proveedor vuelve a vincular por el correo. El identificador del proveedor ({@code subject}) nunca sale de aquí.
 */
@RestController
public class ExternalIdentitiesController {

    private static final Logger log = LoggerFactory.getLogger(ExternalIdentitiesController.class);

    public record IdentityView(String provider, String emailAtLink, Instant linkedAt, Instant lastUsedAt) {
        static IdentityView of(ExternalIdentity i) {
            return new IdentityView(i.getProvider(), i.getEmailAtLink(), i.getLinkedAt(), i.getLastUsedAt());
        }
    }

    private final ExternalIdentityRepository links;
    private final UserAccounts accounts;

    public ExternalIdentitiesController(ExternalIdentityRepository links, UserAccounts accounts) {
        this.links = links;
        this.accounts = accounts;
    }

    @GetMapping("/api/tenant/users/{id}/identities")
    @PreAuthorize("@perm.has('users:manage')")
    @Transactional(readOnly = true)
    public List<IdentityView> listOf(@PathVariable UUID id) {
        requireAccount(id);
        return list(id);
    }

    @DeleteMapping("/api/tenant/users/{id}/identities/{provider}")
    @PreAuthorize("@perm.has('users:manage')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void removeOf(@PathVariable UUID id, @PathVariable String provider) {
        requireAccount(id);
        remove(id, provider);
    }

    @GetMapping("/api/auth/me/identities")
    @Transactional(readOnly = true)
    public List<IdentityView> listMine() {
        return list(me());
    }

    @DeleteMapping("/api/auth/me/identities/{provider}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Transactional
    public void removeMine(@PathVariable String provider) {
        remove(me(), provider);
    }

    private List<IdentityView> list(UUID userId) {
        return links.findByUserId(userId).stream().sorted(Comparator.comparing(ExternalIdentity::getProvider)).map(IdentityView::of).toList();
    }

    private void remove(UUID userId, String provider) {
        ExternalIdentity link = links.findByUserIdAndProvider(userId, provider).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
        links.delete(link);
        log.info("Vínculo {} quitado de la cuenta {}", link.getProvider(), userId);
    }

    private void requireAccount(UUID id) {
        accounts.findById(id).orElseThrow(() -> new DomainException(ErrorCode.NOT_FOUND));
    }

    /** La cuenta de la persona que llama; una sesión de la plataforma no tiene vínculos. */
    private static UUID me() {
        AuthenticatedPrincipal p = AuthenticatedPrincipal.current();
        if (p.kind() != AuthenticatedPrincipal.Kind.USER) throw new DomainException(ErrorCode.FORBIDDEN);
        return p.userId();
    }
}
