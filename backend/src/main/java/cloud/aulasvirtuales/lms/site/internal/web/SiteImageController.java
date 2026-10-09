package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.site.internal.HomeService;
import cloud.aulasvirtuales.lms.site.internal.web.SiteDtos.ImageUploadRequest;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

/** Subida de imágenes de la portada: el {@code AssetController} genérico solo admite BRANDING, así que SITE_IMAGE pasa por aquí. */
@RestController
@RequestMapping("/api/tenant/site/images")
@PreAuthorize("@perm.has('tenant:site:manage')")
public class SiteImageController {

    private final HomeService home;

    public SiteImageController(HomeService home) {
        this.home = home;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public UploadTicket requestUpload(@Valid @RequestBody ImageUploadRequest body) {
        return home.requestImageUpload(body.filename(), body.contentType(), body.sizeBytes(), AuthenticatedPrincipal.current().userId());
    }

    @PostMapping("/{assetId}/complete")
    public AssetView complete(@PathVariable UUID assetId) { return home.completeImage(assetId); }
}
