'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Alert, Button, Dialog, DialogContent, DialogFooter, Skeleton, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { quizErrorMessage } from '@/lib/quiz/errors';
import { useRegrade, useRegradePreview } from '@/lib/quiz/hooks';
import type { QuestionStat, RegradeIncompatibility } from '@/lib/quiz/types';

const REASONS = new Set<string>(['typeChanged', 'optionsChanged']);

/**
 * «Recalificar» una pregunta (spec §8, `course:update`): primero la vista previa («12 cambian, 3 bajan, 2 no cambian: calificadas a mano»),
 * que avisa de que los intentos en curso no se recalifican; si la pregunta cambió de tipo o de opciones explica por qué no se puede y no
 * deja confirmar. Si cambia entre la vista previa y la confirmación, el 409 lo explica igual.
 */
export function QuizRegradeDialog({ courseId, itemId, question, onClose }: { courseId: string; itemId: string; question: Pick<QuestionStat, 'questionId' | 'name'>; onClose: () => void }) {
  const t = useTranslations('quiz.regrade');
  const te = useTranslations('quiz.errors');
  const tc = useTranslations('common');
  const { toast } = useToast();
  const preview = useRegradePreview(courseId, itemId, question.questionId);
  const regrade = useRegrade(courseId, itemId);
  const [refused, setRefused] = useState<RegradeIncompatibility | null>(null);
  const [error, setError] = useState<string | null>(null);

  const summary = preview.data;
  const incompatible = refused ?? summary?.incompatible?.reason ?? null;
  const canConfirm = !!summary && !incompatible && summary.changed > 0;

  const confirm = async () => {
    setError(null);
    try {
      const done = await regrade.mutateAsync(question.questionId);
      toast({ title: t('done', { count: done.changed }), tone: 'success' });
      onClose();
    } catch (e) {
      const reason = isApiError(e) && e.code === 'QUIZ_REGRADE_INCOMPATIBLE' ? (e.problem as unknown as Record<string, unknown> | undefined)?.reason : null;
      if (typeof reason === 'string' && REASONS.has(reason)) setRefused(reason as RegradeIncompatibility);
      else setError(quizErrorMessage(e, te, 'quiz'));
    }
  };

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('title', { name: question.name })} description={t('description')} closeLabel={tc('close')}>
        <div className="grid gap-6">
          {error ? <Alert tone="danger">{error}</Alert> : null}
          {preview.isPending ? <div className="grid gap-3" aria-busy="true"><Skeleton className="h-6 w-64" /><Skeleton className="h-16" /></div>
            : preview.isError ? <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void preview.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
              : incompatible ? <Alert tone="danger">{t(`incompatible.${incompatible}`)}</Alert>
                : (
                  <div className="grid gap-4">
                    <p className="text-base font-medium text-fg-primary">{t('summary', { changed: preview.data.changed, down: preview.data.down, manual: preview.data.unchangedManual })}</p>
                    <p className="text-sm text-fg-muted">{t('summaryHelp')}</p>
                    {preview.data.changed === 0 ? <Alert tone="info">{t('nothing')}</Alert> : null}
                  </div>
                )}
          {/* Las respuestas en curso guardan la versión con la que empezó el intento: hay que volver a recalificar cuando terminen. */}
          {incompatible ? null : <Alert tone="warning">{t('inProgress')}</Alert>}
        </div>
        <DialogFooter>
          <Button variant="secondary" onClick={onClose}>{canConfirm ? tc('cancel') : tc('close')}</Button>
          {canConfirm ? <Button loading={regrade.isPending} onClick={() => void confirm()}>{t('confirm')}</Button> : null}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
