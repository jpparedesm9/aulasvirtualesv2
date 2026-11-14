'use client';
import { Download, PenLine } from 'lucide-react';
import { useFormatter, useTranslations } from 'next-intl';
import { lazy, Suspense, useId, useMemo, useState } from 'react';
import { Alert, Badge, Button, LoadMore, Skeleton, Table, TableBody, TableCell, TableEmpty, TableHead, TableHeader, TableRow } from '@/components/ui';
import { buttonVariants } from '@/components/ui/button';
import { resultsCsvUrl } from '@/lib/quiz/api';
import { useResultAttempts } from '@/lib/quiz/hooks';
import type { AttemptState, QuestionStat, QuizDto, ResultRow, ResultState } from '@/lib/quiz/types';
import { GroupFilter } from '../group-filter';
import { QuizStats } from './quiz-stats';

// Los diálogos solo se descargan al abrirlos.
const QuizAttemptDialog = lazy(() => import('./quiz-attempt-dialog').then((m) => ({ default: m.QuizAttemptDialog })));
const QuizGradeEssays = lazy(() => import('./quiz-grade-essays').then((m) => ({ default: m.QuizGradeEssays })));
const QuizRegradeDialog = lazy(() => import('./quiz-regrade-dialog').then((m) => ({ default: m.QuizRegradeDialog })));

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const FILTERS: readonly (ResultState | null)[] = [null, 'IN_PROGRESS', 'NEEDS_GRADING', 'GRADED'];
const TONE: Record<AttemptState, 'neutral' | 'accent' | 'warning' | 'success'> = { IN_PROGRESS: 'neutral', SUBMITTED: 'accent', NEEDS_GRADING: 'warning', GRADED: 'success' };

/**
 * Pestaña «Resultados» del cuestionario (spec §8; `assignment:grade`, limitada a los paralelos de quien mira): la tabla de intentos con
 * filtros por estado y paralelo y paginación por cursor, cada intento con su revisión completa, «Calificar ensayos», «Exportar CSV» y el
 * acierto por pregunta, desde donde se califica a mano una posición o se recalifica una pregunta. En solo lectura no se califica.
 */
export function QuizResults({ courseId, quiz }: { courseId: string; quiz: QuizDto }) {
  const t = useTranslations('quiz.results');
  if (!quiz.canGrade) return <p className="text-sm text-fg-muted">{t('noAccess')}</p>;
  return <Report courseId={courseId} quiz={quiz} />;
}

function Report({ courseId, quiz }: { courseId: string; quiz: QuizDto }) {
  const t = useTranslations('quiz.results');
  const ts = useTranslations('quiz.student.state');
  const tc = useTranslations('common');
  const f = useFormatter();
  const uid = useId();
  const [state, setState] = useState<ResultState | null>(null);
  const [group, setGroup] = useState<string | null>(null);
  const [viewing, setViewing] = useState<ResultRow | null>(null);
  const [grading, setGrading] = useState<{ question: QuestionStat | null } | null>(null);
  const [regrading, setRegrading] = useState<QuestionStat | null>(null);
  const list = useResultAttempts(courseId, quiz.itemId, { group, state });
  const rows = useMemo(() => {
    const seen = new Set<string>();
    return (list.data?.pages ?? []).flatMap((p) => p.items).filter((r) => !seen.has(r.attemptId) && !!seen.add(r.attemptId));
  }, [list.data]);
  const canWrite = !quiz.readOnly;
  const n = (v: number) => f.number(v, { maximumFractionDigits: 2 });

  const duration = (seconds: number) => {
    if (seconds < 60) return t('seconds', { seconds });
    const minutes = Math.round(seconds / 60);
    return minutes < 60 ? t('minutes', { minutes }) : t('hours', { hours: Math.floor(minutes / 60), minutes: minutes % 60 });
  };
  const none = <><span aria-hidden>—</span><span className="sr-only">{t('noValue')}</span></>;

  return (
    <div className="grid gap-9">
      <section aria-labelledby={`${uid}-h`} className="grid gap-6">
        <div className="flex flex-wrap items-end justify-between gap-4">
          <h3 id={`${uid}-h`} className="text-base font-semibold text-fg-primary">{t('attemptsHeading')}</h3>
          <div className="flex flex-wrap items-center gap-3">
            {canWrite ? <Button variant="secondary" size="sm" leading={<PenLine {...ICON} />} onClick={() => setGrading({ question: null })}>{t('gradeEssays')}</Button> : null}
            <a href={resultsCsvUrl(courseId, quiz.itemId, group)} download aria-describedby={`${uid}-csv`} className={buttonVariants({ variant: 'secondary', size: 'sm' })}>
              <Download {...ICON} className="size-icon-sm" />{t('export')}
            </a>
          </div>
        </div>
        <p id={`${uid}-csv`} className="-mt-3 text-xs text-fg-muted">{t('exportHelp')}</p>

        <div className="flex flex-wrap items-end gap-x-6 gap-y-4">
          <div role="group" aria-label={t('filterLabel')} className="flex flex-wrap items-center gap-3">
            {FILTERS.map((s) => (
              <Button key={s ?? 'all'} size="sm" variant={state === s ? 'primary' : 'secondary'} aria-pressed={state === s} onClick={() => setState(s)}>{t(`filters.${s ?? 'all'}`)}</Button>
            ))}
          </div>
          <GroupFilter courseId={courseId} value={group} onChange={setGroup} />
        </div>

        <p role="status" className="sr-only">{list.isPending ? t('loading') : list.isSuccess ? t('count', { count: rows.length }) : ''}</p>
        {list.isError && rows.length === 0 ? (
          <Alert tone="danger" action={<Button size="sm" variant="secondary" onClick={() => void list.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
        ) : list.isPending ? (
          <div className="grid gap-3" aria-busy="true"><Skeleton className="h-10" /><Skeleton className="h-10" /><Skeleton className="h-10" /></div>
        ) : (
          <div className="grid gap-5">
            <Table stack aria-label={t('tableLabel')}>
              <TableHeader>
                <TableRow>
                  <TableHead>{t('student')}</TableHead><TableHead>{t('number')}</TableHead><TableHead>{t('state')}</TableHead>
                  <TableHead>{t('startedAt')}</TableHead><TableHead>{t('duration')}</TableHead><TableHead>{t('grade')}</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {rows.length === 0 ? <TableEmpty colSpan={6}>{state || group ? t('emptyFiltered') : t('empty')}</TableEmpty> : rows.map((r) => (
                  <TableRow key={r.attemptId}>
                    <TableCell primary rowHeader>{r.name}</TableCell>
                    <TableCell label={t('number')}>
                      <button type="button" aria-haspopup="dialog" aria-label={t('view', { number: r.number, name: r.name })} onClick={() => setViewing(r)}
                        className="rounded-sm text-left text-fg-link underline-offset-2 hover:underline focus-visible:focus-ring">{t('viewShort', { number: r.number })}</button>
                    </TableCell>
                    <TableCell label={t('state')}><Badge tone={TONE[r.state]}>{ts(r.state)}</Badge></TableCell>
                    <TableCell label={t('startedAt')}><time dateTime={r.startedAt}>{f.dateTime(new Date(r.startedAt), { dateStyle: 'medium', timeStyle: 'short' })}</time></TableCell>
                    <TableCell label={t('duration')} className="tabular-nums">{r.durationSeconds != null ? duration(r.durationSeconds) : none}</TableCell>
                    <TableCell label={t('grade')} className="tabular-nums">{r.grade != null ? t('gradeOf', { grade: n(r.grade), max: n(quiz.maxPoints) }) : none}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
            {list.isError ? <Alert tone="warning">{t('loadMoreError')}</Alert> : null}
            <LoadMore hasNextPage={Boolean(list.hasNextPage)} isFetching={list.isFetchingNextPage} paused={list.isError} label={t('loadMore')} onLoadMore={() => void list.fetchNextPage()} />
          </div>
        )}
      </section>

      <QuizStats courseId={courseId} quiz={quiz} onGrade={(question) => setGrading({ question })} onRegrade={setRegrading} />

      <Suspense fallback={null}>
        {viewing ? <QuizAttemptDialog courseId={courseId} quiz={quiz} row={viewing} onClose={() => setViewing(null)} /> : null}
        {grading ? <QuizGradeEssays courseId={courseId} quiz={quiz} question={grading.question} onClose={() => setGrading(null)} /> : null}
        {regrading ? <QuizRegradeDialog courseId={courseId} itemId={quiz.itemId} question={regrading} onClose={() => setRegrading(null)} /> : null}
      </Suspense>
    </div>
  );
}
