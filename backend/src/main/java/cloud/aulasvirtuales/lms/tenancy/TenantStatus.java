package cloud.aulasvirtuales.lms.tenancy;

/**
 * Enum: TenantStatus
 *
 * Status of an institution.
 *
 * - PENDING: being registered; it does not resolve by host until finished.
 * - ACTIVE: operational.
 * - SUSPENDED: suspended by the platform; only the public certificate verification keeps resolving.
 */
public enum TenantStatus { PENDING, ACTIVE, SUSPENDED }
