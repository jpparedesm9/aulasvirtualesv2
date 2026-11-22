package cloud.aulasvirtuales.lms.site;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * Interface: SiteHome
 *
 * API of the site module for the current institution's public home page.
 */
public interface SiteHome {

    /**
     * Class: FeaturedCourse
     *
     * Featured course already resolved (visible ones only).
     */
    record FeaturedCourse(UUID id, String fullName, String summary) { }

    /**
     * Class: PublicHome
     *
     * Published home page: {@code content} is null if it was never published; {@code assets} translates assetId to a public URL (only those that
     * exist and are READY) and {@code courses} are the featured ones that exist and are visible.
     */
    record PublicHome(JsonNode content, int version, boolean showToSignedIn, Map<String, String> assets, List<FeaturedCourse> courses) { }

    /**
     * Function: publicHome
     *
     * Published home page of the current institution.
     */
    PublicHome publicHome();
}
