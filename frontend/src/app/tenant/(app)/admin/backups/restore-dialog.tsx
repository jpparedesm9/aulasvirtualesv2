'use client';
import { useTranslations } from 'next-intl';
import { useRouter } from 'next/navigation';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, Field, Input, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';
import type { BackupJob } from '@/lib/api/types';

export interface RestoreDialogProps { job: BackupJob; slug: string; open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }

export function RestoreDialog({ job, slug, open, onOpenChange, onDone }: RestoreDialogProps) {
  const t = useTranslations('backups');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const router = useRouter();
  const [confirm, setConfirm] = useState('');
  const [safety, setSafety] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (confirm.trim() !== slug) return;
    setPending(true); setError(null);
    try {
      await api.post(`tenant/backups/${job.id}/restore`, { confirm: confirm.trim(), safetyBackup: safety });
      toast({ title: t('restoreStarted'), tone: 'info' });
      await onDone();
      onOpenChange(false);
      router.refresh();
    } catch (e) { setError(isApiError(e) && e.code === 'BACKUP_BUSY' ? t('busy') : te('generic')); } finally { setPending(false); }
  };

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('restoreTitle')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          <Alert tone="warning">{t('restoreWarning')}</Alert>
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Checkbox id="rs-safety" checked={safety} onCheckedChange={setSafety} label={t('restoreSafety')} />
          <Field htmlFor="rs-confirm" label={t('restoreConfirmLabel', { slug })}>
            <Input id="rs-confirm" value={confirm} onChange={(e) => setConfirm(e.target.value)} autoComplete="off" autoCapitalize="none" spellCheck={false} />
          </Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button type="submit" variant="danger" loading={pending} disabled={confirm.trim() !== slug}>{t('restore')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
