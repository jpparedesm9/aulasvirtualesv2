'use client';
import { useTranslations } from 'next-intl';
import { AlertDialog, AlertDialogContent, useToast } from '@/components/ui';
import { periodErrorMessage } from '@/lib/periods/errors';
import { useDeletePeriod } from '@/lib/periods/hooks';
import type { PeriodDto } from '@/lib/periods/types';

/** Confirmación de borrado de un periodo sin cursos. */
export function DeletePeriodDialog({ period, onClose }: { period: PeriodDto; onClose: () => void }) {
  const t = useTranslations('periods');
  const te = useTranslations('periods.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const remove = useDeletePeriod();
  return (
    <AlertDialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <AlertDialogContent title={t('deleteTitle', { name: period.name })} description={t('deleteBody')} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger"
        onConfirm={async () => { await remove.mutateAsync(period.id); toast({ title: t('deleted'), tone: 'success' }); onClose(); }}
        onError={(e) => toast({ title: periodErrorMessage(e, te, te('generic')), tone: 'danger' })} />
    </AlertDialog>
  );
}
