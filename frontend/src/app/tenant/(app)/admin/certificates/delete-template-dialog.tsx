'use client';
import { useTranslations } from 'next-intl';
import { AlertDialog, AlertDialogContent, useToast } from '@/components/ui';
import { useDeleteTemplate } from '@/lib/certificates/admin-hooks';
import { certificateErrorMessage } from '@/lib/certificates/errors';
import type { TemplateView } from '@/lib/certificates/types';

/** Confirmación de borrado. Una plantilla que algún curso usa (409) no se borra: el motivo se muestra y el diálogo sigue abierto. */
export function DeleteTemplateDialog({ template, onClose }: { template: TemplateView; onClose: () => void }) {
  const t = useTranslations('certificates.admin.templates');
  const te = useTranslations('certificates.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const remove = useDeleteTemplate();
  return (
    <AlertDialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <AlertDialogContent title={t('deleteTitle', { name: template.name })} description={t('deleteBody')} confirmLabel={tc('delete')} cancelLabel={tc('cancel')} tone="danger"
        onConfirm={async () => { await remove.mutateAsync(template.id); toast({ title: t('deleted'), tone: 'success' }); onClose(); }}
        onError={(e) => toast({ title: certificateErrorMessage(e, te, te('generic')), tone: 'danger' })} />
    </AlertDialog>
  );
}
