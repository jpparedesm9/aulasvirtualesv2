'use client';
import { Download } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { Badge, Button } from '@/components/ui';
import type { UserImportJob } from '@/lib/user-import/types';
import { IMPORT_STATUS_TONE, ImportCounters, ImportFailure, ImportWelcomes } from './import-progress';

export interface LastImportProps {
  job: UserImportJob;
  /** Descarga en curso del informe. */
  downloading: boolean;
  onDownload: () => void;
}

/**
 * La última carga terminada, encima del selector de archivo cuando no hay ninguna en curso (spec §6.3: el resumen y el informe se
 * conservan 30 días). Así se vuelve a ellos después de cerrar el diálogo, recargar o desde otra cuenta de administración.
 */
export function LastImport({ job, downloading, onDownload }: LastImportProps) {
  const t = useTranslations('userImport');
  const format = useFormatter();
  const date = format.dateTime(new Date(job.createdAt), { dateStyle: 'medium', timeStyle: 'short' });

  return (
    <section aria-labelledby="iu-last-heading" className="grid gap-5 rounded-md border border-border-subtle p-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="grid gap-1">
          <h3 id="iu-last-heading" className="text-sm font-semibold text-fg-default">{t('lastImport')}</h3>
          <p className="text-xs text-fg-muted">{t('lastImportDate', { date })}</p>
        </div>
        <Badge tone={IMPORT_STATUS_TONE[job.status]} dot>{t(`status.${job.status}`)}</Badge>
      </div>
      <ImportCounters job={job} />
      <div className="grid gap-2 text-sm"><ImportWelcomes job={job} /></div>
      <ImportFailure job={job} />
      <div>
        <Button variant="secondary" size="sm" loading={downloading} onClick={onDownload}>
          <Download className="size-icon" strokeWidth={1.75} aria-hidden />{t('report')}
        </Button>
      </div>
    </section>
  );
}
