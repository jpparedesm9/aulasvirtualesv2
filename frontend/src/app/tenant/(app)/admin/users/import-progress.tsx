'use client';
import { useTranslations } from 'next-intl';
import { Alert, Badge, ProgressBar } from '@/components/ui';
import { isActiveImport, type ImportStatus, type UserImportJob } from '@/lib/user-import/types';

const TONE: Record<ImportStatus, 'info' | 'success' | 'danger'> = { PENDING: 'info', RUNNING: 'info', COMPLETED: 'success', FAILED: 'danger' };

/**
 * Avance de un trabajo de carga. Las bienvenidas se cuentan como «entregadas al servicio de correo», nunca «recibidas»: el carril de
 * correo no confirma la recepción (spec §6.4). Siguen saliendo después de que el trabajo termina, a su ritmo.
 */
export function ImportProgress({ job }: { job: UserImportJob }) {
  const t = useTranslations('userImport');
  const percent = job.totalPeople > 0 ? (job.processedPeople / job.totalPeople) * 100 : 0;
  const welcomesPending = !isActiveImport(job.status) && job.welcomesDelivered + job.welcomesFailed < job.welcomesQueued;
  const failure = job.error && t.has(`problems.${job.error}`) ? t(`problems.${job.error}`) : t('failedGeneric');
  const counters = [[t('created'), job.createdCount], [t('existing'), job.existingCount], [t('errorRows'), job.errorRows]] as const;

  return (
    <div className="grid gap-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div role="status"><Badge tone={TONE[job.status]} dot>{t(`status.${job.status}`)}</Badge></div>
        <p className="text-sm tabular-nums text-fg-muted">{t('progress', { processed: job.processedPeople, total: job.totalPeople })}</p>
      </div>
      <ProgressBar value={percent} label={t('progressLabel')} tone={job.status === 'COMPLETED' ? 'success' : 'accent'} />
      <ul className="grid grid-cols-3 gap-4">
        {counters.map(([label, value]) => (
          <li key={label} className="grid gap-1 rounded-md bg-fill-subtle px-5 py-4">
            <span className="text-xs text-fg-muted">{label}</span>
            <span className="text-lg font-semibold tabular-nums text-fg-default">{value}</span>
          </li>
        ))}
      </ul>
      {job.status === 'FAILED' ? <Alert tone="danger">{failure}</Alert> : null}
      {job.sendWelcome ? (
        <div className="grid gap-2 text-sm">
          <p className="tabular-nums text-fg-default">{t('welcomes', { delivered: job.welcomesDelivered, queued: job.welcomesQueued })}</p>
          {job.welcomesFailed > 0 ? <p className="text-status-danger-fg">{t('welcomesFailed', { count: job.welcomesFailed })}</p> : null}
          {welcomesPending ? <p className="text-fg-muted">{t('welcomesPending')}</p> : null}
        </div>
      ) : <p className="text-sm text-fg-muted">{t('welcomesOff')}</p>}
    </div>
  );
}
