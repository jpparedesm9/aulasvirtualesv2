package cloud.aulasvirtuales.lms.tenancy;

import java.util.UUID;

/**
 * Class: TenantStatusChanged
 *
 * Event: The status of the institution {@code tenantId} changed from {@code from} to {@code to} (never published if it does not change). It is published by the
 * platform administration ALWAYS after the commit and without an institution context: listeners must not join the caller's
 * already finished transaction.
 */
public record TenantStatusChanged(UUID tenantId, TenantStatus from, TenantStatus to) { }
