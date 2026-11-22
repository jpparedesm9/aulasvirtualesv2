package cloud.aulasvirtuales.lms.site;

import java.time.Instant;

/**
 * Class: SiteMaintenanceState
 *
 * Maintenance state of an institution at an instant. {@code title} and {@code message} are in the institution's default
 * language and are never null when {@code active} is true; {@code endsAt} is the end of the institution's own window
 * when that window is the one keeping it active and has not yet expired (for {@code Retry-After}; null during a platform hold) and {@code showEndsAt} indicates whether it may be shown to the public.
 */
public record SiteMaintenanceState(boolean active, String title, String message, Instant endsAt, boolean showEndsAt) { }
