'use client';
import { useTranslations } from 'next-intl';
import { useState, type ChangeEvent, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import type { BackupJob, BackupUploadTicket } from '@/lib/api/types';

/** Ticket prefirmado → PUT directo a S3 (con las cabeceras firmadas) → complete (el backend valida el manifest). */
export function ImportBackupDialog({ open, onOpenChange, onDone }: { open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }) {
  const t = useTranslations('backups');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const [file, setFile] = useState<File | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!file) return;
    setPending(true); setError(null);
    try {
      const ticket = await api.post<BackupUploadTicket>('tenant/backups/uploads', { filename: file.name, sizeBytes: file.size });
      const put = await fetch(ticket.uploadUrl, { method: 'PUT', headers: ticket.headers, body: file });
      if (!put.ok) throw new Error(`upload failed: ${put.status}`);
      const job = await api.post<BackupJob>(`tenant/backups/${ticket.jobId}/complete`);
      toast({ title: job.status === 'FAILED' ? t('importFailed') : t('importDone'), tone: job.status === 'FAILED' ? 'danger' : 'success' });
      await onDone();
      onOpenChange(false);
    } catch { setError(t('importFailed')); } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('import')} description={t('importBody')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="ib-file" label={t('importFile')}>
            <input id="ib-file" type="file" accept=".zip,application/zip" onChange={(e: ChangeEvent<HTMLInputElement>) => setFile(e.target.files?.[0] ?? null)}
              className="block w-full text-sm text-fg-default file:mr-5 file:rounded-md file:border-0 file:bg-fill-subtle file:px-6 file:py-3 file:text-sm file:font-medium" />
          </Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" loading={pending} disabled={!file}>{pending ? t('importUploading') : t('import')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
