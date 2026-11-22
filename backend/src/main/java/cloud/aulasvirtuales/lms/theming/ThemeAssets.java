package cloud.aulasvirtuales.lms.theming;

import java.util.Optional;
import java.util.UUID;

/**
 * Interface: ThemeAssets
 *
 * Files of the current institution's theme that other modules need (e.g. the logo in a certificate's PDF).
 */
public interface ThemeAssets {
    /**
     * Function: logoAssetId
     *
     * Logo asset of the current institution's theme; empty if it has none.
     */
    Optional<UUID> logoAssetId();
}
