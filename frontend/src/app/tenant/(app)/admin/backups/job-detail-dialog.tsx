'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { Alert, Dialog, DialogContent, KeyValue, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import type { BackupJob } from '@/lib/api/types';
import { formatBytes } from '@/lib/utils/datetime';
import { filesSkippedLimit } from './job-status';

/** Contenido del paquete: filas por tabla, versión del esquema, huella y avisos de la restauración. */
export function JobDetailDialog({ job, onOpenChange }: { job: BackupJob; onOpenChange: (o: boolean) => void }) {
  const t = useTranslations('backups');
  const tc = useTranslations('common');
  const f = useFormatter();
  const stats = job.stats as Record<string, unknown>;
  const tables = Object.entries(stats).filter(([k, v]) => typeof v === 'number' && k !== 'files' && k !== 'filesRestored').sort(([a], [b]) => a.localeCompare(b)) as [string, number][];
  const skippedLimit = filesSkippedLimit(job);
  const warnings = [
    ...(skippedLimit !== null ? [t('filesSkippedDetail', { limit: formatBytes(skippedLimit) })] : []),
    ...(Array.isArray(stats.warnings) ? (stats.warnings as unknown[]).map(String) : []),
  ];
  const files = typeof stats.files === 'number' ? stats.files : typeof stats.filesRestored === 'number' ? stats.filesRestored : null;
  return (
    <Dialog open onOpenChange={onOpenChange}>
      <DialogContent title={t('detailTitle')} description={job.filename ?? job.id} closeLabel={tc('close')} size="lg" className="max-h-[calc(100dvh-2rem)] overflow-y-auto">
        <div className="grid gap-7">
          {job.error ? <Alert tone="danger" title={t('errorDetail')}>{job.error}</Alert> : null}
          {warnings.length > 0 ? <Alert tone="warning" title={t('warnings')}><ul className="list-disc pl-6">{warnings.map((w) => <li key={w}>{w}</li>)}</ul></Alert> : null}
          <KeyValue columns={2} items={[
            { label: t('date'), value: f.dateTime(new Date(job.createdAt), { dateStyle: 'medium', timeStyle: 'short' }) },
            { label: t('size'), value: formatBytes(job.sizeBytes) },
            { label: t('schemaVersion'), value: job.schemaVersion ?? '—' },
            { label: t('filesCount'), value: files ?? '—' },
            { label: t('sha256'), value: <span className="break-all font-mono text-xs">{job.sha256 ?? '—'}</span> },
            ...(typeof stats.sourceTenant === 'string' ? [{ label: t('sourceTenant'), value: stats.sourceTenant }] : []),
          ]} />
          {tables.length > 0 ? (
            <Table stack aria-label={t('contents')}>
              <TableHeader><TableRow><TableHead>{t('table')}</TableHead><TableHead>{t('rows')}</TableHead></TableRow></TableHeader>
              <TableBody>{tables.map(([name, rows]) => <TableRow key={name}><TableCell primary className="font-mono text-xs">{name}</TableCell><TableCell label={t('rows')}>{rows}</TableCell></TableRow>)}</TableBody>
            </Table>
          ) : null}
        </div>
      </DialogContent>
    </Dialog>
  );
}
