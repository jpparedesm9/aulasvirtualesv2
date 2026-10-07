'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Button, Checkbox, Dialog, DialogContent, DialogFooter, useToast } from '@/components/ui';
import { api } from '@/lib/api/hooks';
import { isApiError } from '@/lib/api/problem';

export function CreateBackupDialog({ open, onOpenChange, onDone }: { open: boolean; onOpenChange: (o: boolean) => void; onDone: () => void | Promise<unknown> }) {
  const t = useTranslations('backups');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const [includeFiles, setIncludeFiles] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [pending, setPending] = useState(false);
  const submit = async () => {
    setPending(true); setError(null);
    try {
      await api.post('tenant/backups', { includeFiles });
      toast({ title: t('started'), tone: 'success' });
      await onDone();
      onOpenChange(false);
    } catch (e) { setError(isApiError(e) && e.code === 'BACKUP_BUSY' ? t('busy') : te('generic')); } finally { setPending(false); }
  };
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent title={t('create')} description={t('createBody')} closeLabel={tc('close')}>
        <div className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Checkbox id="cb-files" checked={includeFiles} onCheckedChange={setIncludeFiles} label={t('includeFiles')} description={t('includeFilesHelp')} />
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={() => onOpenChange(false)}>{tc('cancel')}</Button>
            <Button loading={pending} onClick={submit}>{t('create')}</Button>
          </DialogFooter>
        </div>
      </DialogContent>
    </Dialog>
  );
}
