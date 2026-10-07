import type { UserStatus } from '@/lib/api/types';

export const USER_STATUS_TONE: Record<UserStatus, 'success' | 'warning' | 'danger'> = { ACTIVE: 'success', PENDING: 'warning', SUSPENDED: 'danger' };
