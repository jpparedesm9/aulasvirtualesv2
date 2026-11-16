'use client';
import { useTranslations } from 'next-intl';
import { AlertDialog, AlertDialogContent } from '@/components/ui/alert-dialog';

/** Confirmación de «Cerrar sesión» cuando quedan respuestas de examen sin enviar en el navegador (se borrarían). */
export function LogoutPendingAnswersDialog({ onCancel, onConfirm }: { onCancel: () => void; onConfirm: () => Promise<void> }) {
  const t = useTranslations('nav');
  return (
    <AlertDialog open onOpenChange={(open) => { if (!open) onCancel(); }}>
      <AlertDialogContent tone="danger" title={t('logoutPendingTitle')} description={t('logoutPendingBody')}
        confirmLabel={t('logoutPendingConfirm')} cancelLabel={t('logoutPendingCancel')} onConfirm={onConfirm} />
    </AlertDialog>
  );
}
