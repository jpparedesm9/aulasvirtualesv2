package cloud.aulasvirtuales.lms.site;

import java.time.Instant;

/**
 * Estado de mantenimiento de una institución en un instante. {@code title} y {@code message} van en el idioma por defecto de la
 * institución y nunca son nulos cuando {@code active} es cierto; {@code endsAt} es el fin real de la ventana (para
 * {@code Retry-After}) y {@code showEndsAt} indica si puede mostrarse al público.
 */
public record SiteMaintenanceState(boolean active, String title, String message, Instant endsAt, boolean showEndsAt) { }
