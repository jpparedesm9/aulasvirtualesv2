package cloud.aulasvirtuales.lms.site.internal.web;

import cloud.aulasvirtuales.lms.site.SiteHome;
import cloud.aulasvirtuales.lms.site.internal.MaintenanceService;
import cloud.aulasvirtuales.lms.site.internal.web.SiteDtos.PublicMaintenance;
import org.springframework.context.i18n.LocaleContextHolder;
import java.util.concurrent.TimeUnit;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Portada publicada de la institución resuelta por host (el BFF la cachea y la invalida al publicar). */
@RestController
public class SitePublicController {

    private final SiteHome home;
    private final MaintenanceService maintenance;

    public SitePublicController(SiteHome home, MaintenanceService maintenance) {
        this.home = home;
        this.maintenance = maintenance;
    }

    @GetMapping("/api/public/site/home")
    public ResponseEntity<SiteHome.PublicHome> home() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(30, TimeUnit.SECONDS).cachePublic()).body(home.publicHome());
    }

    /** Estado de mantenimiento en el idioma de {@code Accept-Language}; nunca se cachea (el BFF lo consulta a menudo y cambia de golpe). */
    @GetMapping("/api/public/site/maintenance")
    public ResponseEntity<PublicMaintenance> maintenance() {
        MaintenanceService.PublicState s = maintenance.publicState(LocaleContextHolder.getLocale());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PublicMaintenance(s.active(), s.title(), s.message(), s.endsAt(),
                new SiteDtos.MaintenanceWindow(s.window().hold(), s.window().enabled(), s.window().startsAt(), s.window().endsAt())));
    }
}
