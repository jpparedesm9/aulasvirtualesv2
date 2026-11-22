package cloud.aulasvirtuales.lms.site;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Interface: SiteHome
 *
 * API del módulo site para la portada pública de la institución actual.
 */
public interface SiteHome {

    /**
     * Class: FeaturedCourse
     *
     * Curso destacado ya resuelto (solo visibles).
     */
    record FeaturedCourse(UUID id, String fullName, String summary) { }

    /**
     * Class: PublicHome
     *
     * Portada publicada: {@code content} es nulo si nunca se publicó; {@code assets} traduce assetId a URL pública (solo los que
     * existen y están READY) y {@code courses} son los destacados que existen y son visibles.
     */
    record PublicHome(JsonNode content, int version, boolean showToSignedIn, Map<String, String> assets, List<FeaturedCourse> courses) { }

    /**
     * Function: publicHome
     *
     * Portada publicada de la institución actual.
     */
    PublicHome publicHome();
}
