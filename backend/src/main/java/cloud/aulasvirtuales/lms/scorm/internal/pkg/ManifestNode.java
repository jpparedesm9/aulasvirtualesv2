package cloud.aulasvirtuales.lms.scorm.internal.pkg;

import java.math.BigDecimal;

/**
 * Un ítem de la organización por defecto, listo para {@code scorm_sco}.
 *
 * @param identifier         identificador del ítem, único en el paquete (1 a {@value ManifestParser#MAX_IDENTIFIER} caracteres)
 * @param parentIdentifier   el del ítem padre; {@code null} en el primer nivel
 * @param position           orden en preorden (cada padre antes que sus hijos), desde 0
 * @param title              título del ítem, o su identificador si no tiene; como mucho {@value ManifestParser#MAX_TITLE} caracteres
 * @param href               inicio resuelto con {@code xml:base}, relativo a la raíz del paquete (sin la carpeta raíz), con su
 *                           {@code ?consulta}/{@code #fragmento} si los trae; {@code null} en una carpeta o un recurso sin inicio
 * @param parameters         {@code parameters} del ítem, tal cual (se unen con {@link LaunchPaths#join}); {@code null} sin {@code href}
 * @param masteryScore       1.2 {@code adlcp:masteryscore}, de 0 a 100
 * @param completionThreshold 2004 {@code adlcp:completionThreshold}, de 0 a 1
 * @param scaledPassingScore 2004 {@code minNormalizedMeasure} del objetivo principal con {@code satisfiedByMeasure}, de 0 a 1
 * @param launchData         {@code adlcp:datafromlms} (1.2) o {@code adlcp:dataFromLMS} (2004)
 */
public record ManifestNode(String identifier, String parentIdentifier, int position, String title, ScoKind kind, String href,
        String parameters, BigDecimal masteryScore, BigDecimal completionThreshold, BigDecimal scaledPassingScore, String launchData) {

    /** Tiene archivo de inicio. */
    public boolean launchable() { return href != null; }
}
