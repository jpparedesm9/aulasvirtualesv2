'use client';
import { useTranslations } from 'next-intl';
import { useState, type FormEvent } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Field, Textarea, useToast } from '@/components/ui';
import { useRevokeCertificate } from '@/lib/certificates/admin-hooks';
import { certificateErrorMessage } from '@/lib/certificates/errors';
import type { IssuedItem } from '@/lib/certificates/types';

/**
 * Revocar pide un motivo (el servidor acepta de 1 a 500 caracteres) y conserva el registro y el PDF. Lo usan la lista de la institución y la
 * lista de participantes del curso, por eso solo pide el id y el código.
 */
export function RevokeDialog({ item, onClose }: { item: Pick<IssuedItem, 'id' | 'code'>; onClose: () => void }) {
  const t = useTranslations('certificates.admin.issued');
  const te = useTranslations('certificates.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const revoke = useRevokeCertificate();
  const [reason, setReason] = useState('');
  const [reasonError, setReasonError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    setError(null);
    if (!reason.trim()) { setReasonError(t('reasonRequired')); return; }
    setReasonError(null);
    try {
      await revoke.mutateAsync({ id: item.id, reason });
      toast({ title: t('revokedToast'), tone: 'success' });
      onClose();
    } catch (e) {
      setError(certificateErrorMessage(e, te, te('generic')));
    }
  };

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('revokeTitle', { code: item.code })} description={t('revokeBody')} closeLabel={tc('close')}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          <Field htmlFor="rv-reason" label={t('reason')} help={t('reasonHelp')} error={reasonError} required requiredLabel={tc('required')}>
            <Textarea id="rv-reason" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={500} />
          </Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
            <Button type="submit" variant="danger" loading={revoke.isPending}>{t('revoke')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
