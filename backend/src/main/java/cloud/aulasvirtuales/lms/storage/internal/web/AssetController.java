package cloud.aulasvirtuales.lms.storage.internal.web;

import cloud.aulasvirtuales.lms.shared.error.DomainException;
import cloud.aulasvirtuales.lms.shared.error.ErrorCode;
import cloud.aulasvirtuales.lms.shared.security.AuthenticatedPrincipal;
import cloud.aulasvirtuales.lms.storage.AssetPurpose;
import cloud.aulasvirtuales.lms.storage.Assets;
import cloud.aulasvirtuales.lms.storage.AssetView;
import cloud.aulasvirtuales.lms.storage.UploadRequest;
import cloud.aulasvirtuales.lms.storage.UploadTicket;
import jakarta.validation.Valid;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenant/assets")
@PreAuthorize("@perm.has('assets:upload')")
public class AssetController {

    private final Assets assets;

    public AssetController(Assets assets) {
        this.assets = assets;
    }

    @PostMapping("/uploads")
    @ResponseStatus(HttpStatus.CREATED)
    public UploadTicket requestUpload(@Valid @RequestBody UploadRequest body) {
        // El material de curso tiene su propio endpoint con permisos por curso y cuota (módulo material).
        if (body.purposeOrDefault() != AssetPurpose.BRANDING) throw new DomainException(ErrorCode.ASSET_INVALID, "purpose");
        return assets.requestUpload(body, AuthenticatedPrincipal.current().userId());
    }

    @PostMapping("/{id}/complete")
    public AssetView complete(@PathVariable UUID id) {
        rejectCourseMaterial(id);
        return assets.complete(id);
    }

    @GetMapping("/{id}/url")
    public ResponseEntity<Map<String, String>> url(@PathVariable UUID id) {
        rejectCourseMaterial(id);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("url", assets.accessUrl(id)));
    }

    /** El material de curso se sirve solo desde el módulo material (descarga como adjunto para tipos activos). */
    private void rejectCourseMaterial(UUID id) {
        assets.find(id).filter(a -> AssetPurpose.COURSE_MATERIAL.name().equals(a.purpose()))
                .ifPresent(a -> { throw new DomainException(ErrorCode.ASSET_INVALID, "purpose"); });
    }
}
