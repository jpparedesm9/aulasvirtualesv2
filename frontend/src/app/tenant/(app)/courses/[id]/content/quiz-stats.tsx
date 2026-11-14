'use client';
import { useFormatter, useTranslations } from 'next-intl';
import { useId } from 'react';
import { Alert, Button, Skeleton, Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui';
import { useQuizStats } from '@/lib/quiz/hooks';
import type { QuestionStat, QuizDto } from '@/lib/quiz/types';

/**
 * El acierto por pregunta (spec §8): la fracción media de las respuestas enviadas y, en opción múltiple, cuántos eligieron cada opción.
 * Por fila, «Calificar» (corregir a mano las respuestas a esa pregunta, en cualquier posición) y, con `course:update`, «Recalificar» (no en los ensayos: no se
 * corrigen solos). En solo lectura no hay ninguna de las dos.
 */
export function QuizStats({ courseId, quiz, onGrade, onRegrade }: {
  courseId: string; quiz: QuizDto; onGrade: (question: QuestionStat) => void; onRegrade: (question: QuestionStat) => void;
}) {
  const t = useTranslations('quiz.stats');
  const types = useTranslations('quiz.bank.types');
  const tc = useTranslations('common');
  const f = useFormatter();
  const uid = useId();
  const stats = useQuizStats(courseId, quiz.itemId);
  const canWrite = !quiz.readOnly;
  const canRegrade = (s: QuestionStat) => canWrite && quiz.canEdit && s.type !== 'ESSAY';

  return (
    <section aria-labelledby={`${uid}-h`} className="grid gap-5">
      <div className="grid gap-1">
        <h3 id={`${uid}-h`} className="text-base font-semibold text-fg-primary">{t('heading')}</h3>
        <p className="max-w-prose text-sm text-fg-muted">{t('description')}</p>
      </div>
      {stats.isPending ? <Skeleton className="h-24" aria-hidden /> : stats.isError ? (
        <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void stats.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
      ) : stats.data.length === 0 ? <p className="text-sm text-fg-muted">{t('empty')}</p> : (
        <Table stack aria-labelledby={`${uid}-h`}>
          <TableHeader>
            <TableRow>
              <TableHead>{t('question')}</TableHead><TableHead>{t('type')}</TableHead><TableHead>{t('answered')}</TableHead><TableHead>{t('mean')}</TableHead>
              {canWrite ? <TableHead><span className="sr-only">{tc('actions')}</span></TableHead> : null}
            </TableRow>
          </TableHeader>
          <TableBody>
            {stats.data.map((s) => (
              <TableRow key={s.questionId}>
                <TableCell primary rowHeader>
                  <span className="block text-fg-primary">{s.name}</span>
                  <span className="block text-xs font-normal text-fg-muted">{t('position', { number: s.position + 1 })}</span>
                  {s.options?.length ? (
                    <ul aria-label={t('choices', { name: s.name })} className="mt-2 grid gap-1 text-xs font-normal text-fg-muted">
                      {s.options.map((o) => <li key={o.optionId} className="tabular-nums">{t('choice', { text: o.text, count: o.chosen })}</li>)}
                    </ul>
                  ) : null}
                </TableCell>
                <TableCell label={t('type')}>{types(s.type)}</TableCell>
                <TableCell label={t('answered')} className="tabular-nums">{f.number(s.answered)}</TableCell>
                <TableCell label={t('mean')} className="tabular-nums">
                  {s.meanFraction != null ? f.number(s.meanFraction, { style: 'percent', maximumFractionDigits: 1 }) : <span className="text-fg-muted">{t('noMean')}</span>}
                </TableCell>
                {canWrite ? (
                  <TableCell className="whitespace-nowrap text-right">
                    <span className="inline-flex flex-wrap justify-end gap-2">
                      <Button variant="ghost" size="sm" aria-haspopup="dialog" aria-label={t('gradeNamed', { name: s.name })} onClick={() => onGrade(s)}>{t('grade')}</Button>
                      {canRegrade(s) ? (
                        <Button variant="ghost" size="sm" aria-haspopup="dialog" aria-label={t('regradeNamed', { name: s.name })} onClick={() => onRegrade(s)}>{t('regrade')}</Button>
                      ) : null}
                    </span>
                  </TableCell>
                ) : null}
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}
    </section>
  );
}
