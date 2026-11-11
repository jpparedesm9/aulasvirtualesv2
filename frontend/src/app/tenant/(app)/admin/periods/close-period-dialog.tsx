'use client';
import { useTranslations } from 'next-intl';
import { AlertDialog, AlertDialogContent, useToast } from '@/components/ui';
import { periodErrorMessage } from '@/lib/periods/errors';
import { useSetPeriodStatus } from '@/lib/periods/hooks';
import type { PeriodDto } from '@/lib/periods/types';

/** Confirmación de cierre: dice cuántos cursos del periodo pasan a solo lectura (reabrirlo los devuelve). */
export function ClosePeriodDialog({ period, onClose }: { period: PeriodDto; onClose: () => void }) {
  const t = useTranslations('periods');
  const te = useTranslations('periods.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const setStatus = useSetPeriodStatus();
  return (
    <AlertDialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <AlertDialogContent title={t('closeTitle', { name: period.name })} confirmLabel={t('closeConfirm')} cancelLabel={tc('cancel')} tone="danger"
        description={<><span className="block">{t('closeBody', { count: period.courseCount ?? 0 })}</span><span className="mt-3 block">{t('closeReopen')}</span></>}
        onConfirm={async () => { await setStatus.mutateAsync({ id: period.id, status: 'CLOSED' }); toast({ title: t('closed'), tone: 'success' }); onClose(); }}
        onError={(e) => toast({ title: periodErrorMessage(e, te, te('generic')), tone: 'danger' })} />
    </AlertDialog>
  );
}
