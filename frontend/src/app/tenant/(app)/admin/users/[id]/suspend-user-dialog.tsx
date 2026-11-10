'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { RefundOption } from '@/components/app/refund-option';
import { AlertDialog, AlertDialogContent, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { membershipApi } from '@/lib/membership/api';
import { useCancelPreview } from '@/lib/membership/hooks';

export interface SuspendUserDialogProps {
  userId: string; name: string; open: boolean; onOpenChange: (open: boolean) => void;
  /** Con `membership:manage` se consulta la vista previa de la baja y se ofrece el reembolso; sin él, solo el aviso general. */
  canManageMembership: boolean;
  /** Suspende de verdad (el PATCH de estado). Se llama al confirmar, después de cancelar y reembolsar si se pidió. */
  onSuspend: () => Promise<void>;
}

/**
 * Confirmación de suspender a un usuario: suspenderlo cancela el cobro de su membresía (spec cancelación §4.5). Quien administra membresías ve si el usuario paga y puede
 * reembolsarle el último pago; en ese caso la baja con reembolso se pide ANTES del cambio de estado.
 */
export function SuspendUserDialog(props: SuspendUserDialogProps) {
  return <AlertDialog open={props.open} onOpenChange={props.onOpenChange}>{props.open ? <Content {...props} /> : null}</AlertDialog>;
}

function Content({ userId, name, onOpenChange, canManageMembership, onSuspend }: SuspendUserDialogProps) {
  const t = useTranslations('admin.users.suspend');
  const tc = useTranslations('common');
  const tr = useTranslations('membership.refund');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const preview = useCancelPreview(userId, canManageMembership);
  const [refund, setRefund] = useState(false);
  const pays = canManageMembership && preview.data?.cancellable === true;

  const confirm = async () => {
    if (pays && refund && preview.data?.refundable) {
      try {
        const r = await membershipApi.cancelMember(userId, { refundLastPayment: true, note: null });
        if (r.refund === 'FAILED') toast({ title: t('refundFailed'), tone: 'info' });
      } catch (e) {
        // 409 BILLING_STATE: ya no hay nada que cancelar (otra persona o el cobro se adelantó); la suspensión sigue su curso.
        if (!(isApiError(e) && e.code === 'BILLING_STATE')) throw e;
      }
    }
    onOpenChange(false);
    await onSuspend();
  };
  const onError = (error: unknown) => {
    if (isApiError(error) && error.code === 'MEMBERSHIP_REFUND_NOT_ALLOWED') {
      setRefund(false);
      void preview.refetch();
      toast({ title: tr('notAllowed'), tone: 'danger' });
    } else toast({ title: te('generic'), tone: 'danger' });
  };
  return (
    <AlertDialogContent tone="danger" title={t('title', { name })} confirmLabel={t('confirm')} cancelLabel={tc('cancel')} onConfirm={confirm} onError={onError}
      description={canManageMembership ? (pays && preview.data ? (
        <div className="grid gap-6">
          <p>{t('paying')}</p>
          <RefundOption id="suspend-refund" preview={preview.data} checked={refund} onCheckedChange={setRefund} />
        </div>
      ) : undefined) : <p>{t('general')}</p>} />
  );
}
