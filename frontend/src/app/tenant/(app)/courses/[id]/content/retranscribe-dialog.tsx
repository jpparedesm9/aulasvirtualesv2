'use client';
import { useTranslations } from 'next-intl';
import { AlertDialog, AlertDialogContent, useToast } from '@/components/ui';
import { materialErrorMessage } from '@/lib/material/errors';
import { useRequestVideoTranscription } from '@/lib/material/knowledge';

/** Confirmación de «Volver a transcribir» (chunk propio: solo se descarga al pulsar el botón). */
export function RetranscribeDialog({ courseId, itemId, open, onOpenChange }: { courseId: string; itemId: string; open: boolean; onOpenChange: (open: boolean) => void }) {
  const t = useTranslations('videoKnowledge');
  const tm = useTranslations('material');
  const tc = useTranslations('common');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const request = useRequestVideoTranscription(courseId, itemId);
  return (
    <AlertDialog open={open} onOpenChange={onOpenChange}>
      <AlertDialogContent title={t('retranscribe')} description={t('retranscribeConfirm')} confirmLabel={t('retranscribe')} cancelLabel={tc('cancel')}
        onError={(e) => { onOpenChange(false); toast({ title: materialErrorMessage(e, tm, te('generic')), tone: 'danger' }); }}
        onConfirm={async () => { await request.mutateAsync({ reanalyze: true }); onOpenChange(false); toast({ title: t('transcribeRequested'), tone: 'success' }); }} />
    </AlertDialog>
  );
}
