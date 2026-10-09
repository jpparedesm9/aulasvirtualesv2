package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.site.SiteHome;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Portada publicada de la institución resuelta por host (el BFF la cachea y la invalida al publicar). */
@RestController
public class SitePublicController {

    private final SiteHome home;

    public SitePublicController(SiteHome home) { this.home = home; }

    @GetMapping("/api/public/site/home")
    public ResponseEntity<SiteHome.PublicHome> home() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.SECONDS).cachePublic()).body(home.publicHome());
    }
}
