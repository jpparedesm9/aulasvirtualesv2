'use client';
import { useQueryClient } from '@tanstack/react-query';
import { Download, Info, RotateCcw, Trash2 } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { useState } from 'react';
import { PageHeader } from '@/components/app/page-header';
import { AlertDialog, AlertDialogContent, Badge, Button, IconButton, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow, useToast } from '@/components/ui';
import { api, useApiQuery } from '@/lib/api/hooks';
import type { BackupDownload, BackupJob, BackupPolicy, PageResponse } from '@/lib/api/types';
import { formatBytes } from '@/lib/utils/datetime';
import { filesSkippedLimit, isActiveJob, JOB_TONE } from './job-status';
import { LazyCreateBackupDialog, LazyImportBackupDialog, LazyRestoreDialog } from './lazy';
import { JobDetailDialog } from './job-detail-dialog';
import { PolicyCard } from './policy-card';

export function BackupsView({ initial, initialPolicy, slug }: { initial: PageResponse<BackupJob>; initialPolicy: BackupPolicy; slug: string }) {
  const t = useTranslations('backups');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const f = useFormatter();
  const { toast } = useToast();
  const qc = useQueryClient();
  const { data = initial } = useApiQuery<PageResponse<BackupJob>>(['backups'], 'tenant/backups?page=0&size=25', {
    initialData: initial, refetchInterval: (d) => (d?.content.some((j) => isActiveJob(j.status)) ? 3000 : false),
  });
  const [dialog, setDialog] = useState<null | 'create' | 'import'>(null);
  const [mounted, setMounted] = useState<Record<string, boolean>>({});
  const [restoring, setRestoring] = useState<BackupJob | null>(null);
  const [deleting, setDeleting] = useState<BackupJob | null>(null);
  const [detail, setDetail] = useState<BackupJob | null>(null);
  const open = (d: 'create' | 'import') => { setMounted((m) => ({ ...m, [d]: true })); setDialog(d); };
  const refresh = () => qc.invalidateQueries({ queryKey: ['backups'] });
  const busy = data.content.some((j) => isActiveJob(j.status));

  const download = async (job: BackupJob) => {
    try {
      const link = await api.get<BackupDownload>(`tenant/backups/${job.id}/download`);
      const a = document.createElement('a');
      a.href = link.url; a.download = link.filename; a.rel = 'noopener';
      document.body.appendChild(a); a.click(); a.remove();
      toast({ title: t('downloadPreparing'), tone: 'success' });
    } catch { toast({ title: te('generic'), tone: 'danger' }); }
  };
  const remove = async () => {
    if (!deleting) return;
    await api.delete(`tenant/backups/${deleting.id}`);
    toast({ title: t('deleted'), tone: 'success' });
    setDeleting(null);
    await refresh();
  };
  const canDownload = (j: BackupJob) => j.status === 'COMPLETED' && j.kind !== 'RESTORE';

  return (
    <div className="flex flex-col gap-8">
      <PageHeader title={t('title')} description={t('description')}
        actions={<><Button variant="secondary" onClick={() => open('import')}>{t('import')}</Button><Button onClick={() => open('create')} disabled={busy}>{t('create')}</Button></>} />
      <Table stack aria-label={t('tableLabel')}>
        <TableHeader>
          <TableRow><TableHead>{t('date')}</TableHead><TableHead>{t('kind')}</TableHead><TableHead>{t('status')}</TableHead><TableHead>{t('size')}</TableHead><TableHead><span className="sr-only">{t('actions')}</span></TableHead></TableRow>
        </TableHeader>
        <TableBody>
          {data.content.length === 0 ? <TableEmpty colSpan={5}>{t('empty')}</TableEmpty> : data.content.map((j) => (
            <TableRow key={j.id}>
              <TableCell primary>
                {f.dateTime(new Date(j.createdAt), { dateStyle: 'medium', timeStyle: 'short' })}
              </TableCell>
              <TableCell label={t('kind')}>
                <div className="flex flex-wrap items-center gap-3">{t(`kind${j.kind}`)}{j.kind === 'BACKUP' ? <Badge tone="neutral">{t(`trigger${j.trigger}`)}</Badge> : null}{j.includeFiles && j.kind === 'BACKUP' ? <Badge tone="accent">{t('policyFiles')}</Badge> : null}</div>
              </TableCell>
              <TableCell label={t('status')}>
                <div className="grid gap-2"><Badge tone={JOB_TONE[j.status]} dot>{t(`status${j.status}`)}</Badge>{j.error ? <span className="text-xs text-status-danger-fg" title={t('errorDetail')}>{j.error}</span> : null}{filesSkippedLimit(j) !== null ? <span className="text-xs text-status-warning-fg">{t('filesSkipped', { limit: formatBytes(filesSkippedLimit(j)) })}</span> : null}</div>
              </TableCell>
              <TableCell label={t('size')}>{formatBytes(j.sizeBytes)}</TableCell>
              <TableCell>
                <div className="flex justify-end gap-2">
                  <IconButton label={`${t('detail')}: ${j.filename ?? j.id}`} variant="ghost" size="sm" onClick={() => setDetail(j)}><Info className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton>
                  {canDownload(j) ? <IconButton label={`${t('download')}: ${j.filename ?? j.id}`} variant="ghost" size="sm" onClick={() => download(j)}><Download className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
                  {canDownload(j) ? <IconButton label={`${t('restore')}: ${j.filename ?? j.id}`} variant="ghost" size="sm" disabled={busy} onClick={() => setRestoring(j)}><RotateCcw className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
                  {!isActiveJob(j.status) ? <IconButton label={`${t('delete')}: ${j.filename ?? j.id}`} variant="ghost" size="sm" onClick={() => setDeleting(j)}><Trash2 className="size-icon" strokeWidth={1.75} aria-hidden /></IconButton> : null}
                </div>
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      <PolicyCard initial={initialPolicy} />
      {detail ? <JobDetailDialog job={detail} onOpenChange={(o) => { if (!o) setDetail(null); }} /> : null}
      {mounted.create ? <LazyCreateBackupDialog open={dialog === 'create'} onOpenChange={(o) => setDialog(o ? 'create' : null)} onDone={refresh} /> : null}
      {mounted.import ? <LazyImportBackupDialog open={dialog === 'import'} onOpenChange={(o) => setDialog(o ? 'import' : null)} onDone={refresh} /> : null}
      {restoring ? <LazyRestoreDialog job={restoring} slug={slug} open onOpenChange={(o) => { if (!o) setRestoring(null); }} onDone={refresh} /> : null}
      <AlertDialog open={deleting !== null} onOpenChange={(o) => { if (!o) setDeleting(null); }}>
        {deleting ? <AlertDialogContent title={t('deleteConfirm')} description={t('deleteBody')} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger" onConfirm={remove} onError={() => toast({ title: te('generic'), tone: 'danger' })} /> : null}
      </AlertDialog>
    </div>
  );
}
