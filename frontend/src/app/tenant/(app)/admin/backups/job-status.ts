import type { BackupStatus } from '@/lib/api/types';

export const JOB_TONE: Record<BackupStatus, 'neutral' | 'info' | 'success' | 'danger' | 'warning'> = {
  AWAITING_UPLOAD: 'warning', PENDING: 'info', RUNNING: 'info', COMPLETED: 'success', FAILED: 'danger',
};

export const isActiveJob = (s: BackupStatus) => s === 'PENDING' || s === 'RUNNING';
