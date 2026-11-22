package cloud.aulasvirtuales.lms.theming;

import java.util.Optional;
import java.util.UUID;

/**
 * Interface: ThemeAssets
 *
 * Archivos del tema de la institución actual que otros módulos necesitan (p. ej. el logo en el PDF de un certificado).
 */
public interface ThemeAssets {
    /**
     * Function: logoAssetId
     *
     * Asset del logo del tema de la institución actual; vacío si no tiene.
     */
    Optional<UUID> logoAssetId();
}
