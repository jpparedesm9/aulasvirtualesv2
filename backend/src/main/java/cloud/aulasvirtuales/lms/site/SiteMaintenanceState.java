package cloud.aulasvirtuales.lms.site;

import java.time.Instant;

/**
 * Class: SiteMaintenanceState
 *
 * Estado de mantenimiento de una institución en un instante. {@code title} y {@code message} van en el idioma por defecto de la
 * institución y nunca son nulos cuando {@code active} es cierto; {@code endsAt} es el fin de la ventana propia de la institución
 * cuando esa ventana es la que la tiene activa y aún no ha vencido (para {@code Retry-After}; nulo durante una retención de plataforma) y {@code showEndsAt} indica si puede mostrarse al público.
 */
public record SiteMaintenanceState(boolean active, String title, String message, Instant endsAt, boolean showEndsAt) { }
