import type { TenantStatus } from '@/lib/tenant/types';

export const STATUS_TONE: Record<TenantStatus, 'success' | 'danger' | 'warning'> = { ACTIVE: 'success', SUSPENDED: 'danger', PENDING: 'warning' };
