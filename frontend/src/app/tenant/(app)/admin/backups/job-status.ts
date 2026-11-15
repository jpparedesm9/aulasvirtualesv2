import type { BackupJob, BackupStatus } from '@/lib/api/types';

export const JOB_TONE: Record<BackupStatus, 'neutral' | 'info' | 'success' | 'danger' | 'warning'> = {
  AWAITING_UPLOAD: 'warning', PENDING: 'info', RUNNING: 'info', COMPLETED: 'success', FAILED: 'danger',
};

export const isActiveJob = (s: BackupStatus) => s === 'PENDING' || s === 'RUNNING';

/**
 * Tope (bytes) cuando un respaldo automático se guardó sin archivos porque no cabían (`stats.filesSkipped`, motivo `too-large`);
 * `null` en cualquier otro caso.
 */
export function filesSkippedLimit(job: BackupJob): number | null {
  const skipped = (job.stats as Record<string, unknown>).filesSkipped as { reason?: unknown; limitBytes?: unknown } | undefined;
  return skipped?.reason === 'too-large' && typeof skipped.limitBytes === 'number' ? skipped.limitBytes : null;
}
