package cloud.aulasvirtuales.lms.scorm.internal.pkg;

/**
 * Tipo de un nodo del árbol: {@code SCO} (con seguimiento; siempre con inicio), {@code ASSET} (recurso sin seguimiento; puede no tener
 * inicio si su {@code href} falta, es absoluto o no está en el {@code .zip}) y {@code FOLDER} (ítem sin recurso; nunca tiene inicio).
 */
public enum ScoKind { SCO, ASSET, FOLDER }
