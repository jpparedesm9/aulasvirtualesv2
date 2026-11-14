'use client';
import { useTranslations } from 'next-intl';
import type { ReactNode } from 'react';
import { Alert, Button, Dialog, DialogContent, Skeleton } from '@/components/ui';
import { useStaffAttempt } from '@/lib/quiz/hooks';
import type { QuizDto, ResultRow } from '@/lib/quiz/types';
import { questionNumbers } from '../quizzes/[itemId]/attempt/[attemptId]/question-renderers';
import { orderedQuestions, ReviewQuestion, ReviewSummary } from '../quizzes/[itemId]/attempt/[attemptId]/review-view';

/**
 * Un intento de la tabla de resultados, como lo ve el personal: todo lo de la revisión (nota, acierto, respuesta correcta, retroalimentación
 * y comentarios), con las mismas piezas que la revisión del estudiante.
 */
export function QuizAttemptDialog({ courseId, quiz, row, onClose }: { courseId: string; quiz: QuizDto; row: ResultRow; onClose: () => void }) {
  const t = useTranslations('quiz.results');
  const tc = useTranslations('common');
  const q = useStaffAttempt(courseId, quiz.itemId, row.attemptId);

  let body: ReactNode;
  if (q.isPending) body = <div className="grid gap-4" aria-busy="true"><Skeleton className="h-20" /><Skeleton className="h-40" /></div>;
  else if (q.isError) body = <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void q.refetch()}>{tc('retry')}</Button>}>{t('attemptLoadError')}</Alert>;
  else {
    const a = q.data;
    const numbers = questionNumbers(a);
    body = (
      <div className="grid gap-6">
        <ReviewSummary attempt={a} />
        {orderedQuestions(a).map((x) => <ReviewQuestion key={x.position} question={x} number={numbers.get(x.position)} level={3} staff />)}
      </div>
    );
  }

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={t('attemptTitle', { number: row.number, name: row.name })} closeLabel={tc('close')} size="lg" className="max-w-4xl">
        {body}
      </DialogContent>
    </Dialog>
  );
}
