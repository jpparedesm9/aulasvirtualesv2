package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.settings.PlatformSettings;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.shared.tenant.TenantContext;
import cloud.aulasvirtuales.lms.site.internal.HomeService;
import cloud.aulasvirtuales.lms.site.internal.web.SiteDtos.*;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Administración de la portada de la institución (spec §5). */
@RestController
@RequestMapping("/api/tenant/site/home")
@PreAuthorize("@perm.has('tenant:site:manage')")
public class SiteAdminController {

    private final HomeService home;
    private final PlatformSettings settings;

    public SiteAdminController(HomeService home, PlatformSettings settings) {
        this.home = home;
        this.settings = settings;
    }

    @GetMapping
    public HomeView get() { return dto(home.current()); }

    @PutMapping("/draft")
    public DraftSaved saveDraft(@Valid @RequestBody SaveDraftRequest body) {
        return new DraftSaved(home.saveDraft(body.expectedVersion(), body.content(), actor()));
    }

    @PostMapping("/publish")
    public HomeView publish(@Valid @RequestBody(required = false) PublishRequest body) {
        HomeService.Publication p = home.publish(body == null ? null : body.note(), actor());
        if (p.changed()) audit("site.home.publish", "version=" + p.home().publishedVersion());
        return dto(p.home());
    }

    @GetMapping("/revisions")
    public List<RevisionSummary> revisions() {
        return home.revisions().stream().map(r -> new RevisionSummary(r.id(), r.version(), r.note(), r.createdAt(), r.createdBy())).toList();
    }

    @GetMapping("/revisions/{id}")
    public RevisionContent revision(@PathVariable UUID id) { return new RevisionContent(home.revisionContent(id)); }

    @PostMapping("/revisions/{id}/restore")
    public HomeView restore(@PathVariable UUID id) {
        HomeService.Home h = home.restore(id, actor());
        audit("site.home.restore", "revision=" + id + " draftVersion=" + h.draftVersion());
        return dto(h);
    }

    @PutMapping("/settings")
    public HomeView settings(@Valid @RequestBody SettingsRequest body) {
        return dto(home.updateSettings(body.showToSignedIn(), actor()));
    }

    @PostMapping("/discard")
    public HomeView discard() { return dto(home.discard(actor())); }

    private void audit(String action, String detail) {
        settings.recordAudit(actor(), action, null, "tenant=" + TenantContext.require() + " " + detail);
    }

    private static UUID actor() { return AuthenticatedPrincipal.current().userId(); }

    private static HomeView dto(HomeService.Home h) {
        return new HomeView(h.draft(), h.draftVersion(), h.publishedVersion(), h.publishedAt(), h.dirty(), h.showToSignedIn(), h.assets());
    }
}
