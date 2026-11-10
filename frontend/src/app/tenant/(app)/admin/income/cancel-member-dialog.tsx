'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { RefundOption } from '@/components/app/refund-option';
import { AlertDialog, AlertDialogContent, Field, Textarea, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { useCancelMember, useCancelPreview } from '@/lib/membership/hooks';

const MAX_NOTE = 500;

export interface CancelMemberDialogProps { userId: string; name: string; open: boolean; onOpenChange: (open: boolean) => void }

/**
 * Cancelar el cobro de un miembro desde Ingresos (spec cancelación §4.4): nota opcional y, si el backend lo permite, reembolsar el último pago. La casilla sale de la
 * vista previa (`cancel-preview`): con la cifra que se descuenta, o desactivada con su explicación. Dos clics: «Cancelar suscripción» en la fila y confirmar aquí.
 */
export function CancelMemberDialog({ userId, name, open, onOpenChange }: CancelMemberDialogProps) {
  return <AlertDialog open={open} onOpenChange={onOpenChange}>{open ? <Content userId={userId} name={name} onOpenChange={onOpenChange} /> : null}</AlertDialog>;
}

function Content({ userId, name, onOpenChange }: Omit<CancelMemberDialogProps, 'open'>) {
  const t = useTranslations('admin.income.cancelDialog');
  const tc = useTranslations('common');
  const tr = useTranslations('membership.refund');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const preview = useCancelPreview(userId);
  const cancel = useCancelMember(userId);
  const [refund, setRefund] = useState(false);
  const [note, setNote] = useState('');

  const confirm = async () => {
    const r = await cancel.mutateAsync({ refundLastPayment: refund && preview.data?.refundable === true, note: note.trim() || null });
    toast(r.refund === 'DONE' ? { title: t('doneRefunded'), tone: 'success' } : r.refund === 'FAILED' ? { title: t('doneRefundFailed'), tone: 'info' } : { title: t('done'), tone: 'success' });
    onOpenChange(false);
  };
  const onError = (error: unknown) => {
    if (isApiError(error) && error.code === 'MEMBERSHIP_REFUND_NOT_ALLOWED') {
      // El reembolso dejó de ser posible desde que se abrió el diálogo: no se canceló nada, se relee la vista previa.
      setRefund(false);
      void preview.refetch();
      toast({ title: tr('notAllowed'), tone: 'danger' });
    } else if (isApiError(error) && error.code === 'BILLING_STATE') {
      toast({ title: t('nothingToCancel'), tone: 'info' });
      onOpenChange(false);
    } else toast({ title: te('generic'), tone: 'danger' });
  };
  return (
    <AlertDialogContent tone="danger" title={t('title', { name })} confirmLabel={t('confirm')} cancelLabel={tc('cancel')} onConfirm={confirm} onError={onError}
      description={(
        <div className="grid gap-6">
          <p>{t('body')}</p>
          {preview.isPending ? <p role="status" className="text-xs text-fg-muted">{tc('loading')}</p> : preview.data ? (
            <RefundOption id="cancel-member-refund" preview={preview.data} checked={refund} onCheckedChange={setRefund} />
          ) : <p className="text-xs text-fg-muted">{t('previewError')}</p>}
          <Field htmlFor="cancel-member-note" label={t('note')}>
            <Textarea id="cancel-member-note" maxLength={MAX_NOTE} value={note} onChange={(e) => setNote(e.target.value)} />
          </Field>
        </div>
      )} />
  );
}
