'use client';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useId, useRef, useState, type FormEvent, type ReactNode } from 'react';
import { Alert, Badge, Button, Dialog, DialogContent, Field, Input, Skeleton, Textarea, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { parsePoints } from '@/lib/gradebook/format';
import { fieldProblems, quizErrorMessage } from '@/lib/quiz/errors';
import { useGradeAnswer, useToGrade } from '@/lib/quiz/hooks';
import type { AttemptQuestion, QuestionStat, QuizDto, ToGradeRow } from '@/lib/quiz/types';
import { Markdown } from '@/lib/site/markdown';
import { ReviewAnswer } from '../quizzes/[itemId]/attempt/[attemptId]/review-view';

/** Backend `ManualGradingService.MAX_COMMENT`. */
const MAX_COMMENT = 10_000;

type GroupBy = 'question' | 'attempt';
/** `spread`: en un grupo por pregunta, la pregunta salió en posiciones distintas (casillas al azar): cada respuesta dice la suya. */
interface Group { key: string; rows: ToGradeRow[]; first: ToGradeRow; spread: boolean }

/**
 * Una respuesta por calificar con la forma de una pregunta del intento, para mostrarla con la misma revisión. Llega en la forma del
 * banco: al emparejar, `pairIdToAnswer` lleva el texto de la respuesta elegida, así que las respuestas son esos mismos textos.
 */
function asQuestion(r: ToGradeRow): AttemptQuestion {
  const answers = r.response?.type === 'matched' ? [...new Set(Object.values(r.response.pairIdToAnswer))].map((text) => ({ id: text, text })) : undefined;
  return { position: r.position, page: 0, type: r.type, textMd: r.textMd, images: [], pointsMax: r.pointsMax, options: r.options ?? undefined, answers, response: r.response ?? null, seq: 0, flagged: false };
}

/**
 * «Calificar ensayos» (spec §8, `assignment:grade`): sin `question`, los ensayos de los intentos por calificar, agrupados por pregunta o
 * por intento; con ella (desde «Calificar» en el acierto por pregunta), todas las respuestas enviadas a esa pregunta del banco, en la
 * posición en que le tocó a cada intento (corregir a mano una pregunta automática, también con casillas al azar). Cada respuesta lleva sus
 * puntos (0 al puntaje, hasta 2 decimales) y un comentario; al guardar pasa a «Calificada» en su sitio (sin saltar la lista).
 */
export function QuizGradeEssays({ courseId, quiz, question, onClose }: {
  courseId: string; quiz: QuizDto; question: Pick<QuestionStat, 'questionId' | 'name'> | null; onClose: () => void;
}) {
  const t = useTranslations('quiz.grade');
  const tc = useTranslations('common');
  const locale = useLocale();
  const questionId = question?.questionId ?? null;
  const list = useToGrade(courseId, quiz.itemId, questionId);
  const [by, setBy] = useState<GroupBy>('question');
  const groupBy: GroupBy = question ? 'question' : by;

  const questionTitle = (r: ToGradeRow) => t('question', { number: r.position + 1, name: r.questionName });
  const attemptTitle = (r: ToGradeRow) => t('attempt', { name: r.name, number: r.number });
  const groups: Group[] = [];
  for (const r of list.data ?? []) {
    const key = groupBy === 'question' ? r.questionId : r.attemptId;
    const g = groups.find((x) => x.key === key);
    if (g) {
      g.rows.push(r);
      g.spread ||= r.position !== g.first.position;
    } else groups.push({ key, rows: [r], first: r, spread: false });
  }
  if (groupBy === 'question') groups.sort((a, b) => a.first.position - b.first.position);
  const groupTitle = (g: Group) => (groupBy === 'attempt' ? attemptTitle(g.first) : g.spread ? g.first.questionName : questionTitle(g.first));
  const cardTitle = (g: Group, r: ToGradeRow) => (groupBy === 'attempt' ? questionTitle(r)
    : g.spread ? t('attemptAt', { name: r.name, number: r.number, position: r.position + 1 }) : attemptTitle(r));

  return (
    <Dialog open onOpenChange={(o) => { if (!o) onClose(); }}>
      <DialogContent title={question ? t('titleQuestion', { name: question.name }) : t('title')} description={question ? t('descriptionQuestion') : t('description')}
        closeLabel={tc('close')} size="lg" className="max-w-4xl">
        <div className="grid gap-8">
          {!question && (list.data?.length ?? 0) > 0 ? (
            <div role="group" aria-label={t('groupBy')} className="flex flex-wrap items-center gap-3">
              {(['question', 'attempt'] as const).map((k) => (
                <Button key={k} size="sm" variant={by === k ? 'primary' : 'secondary'} aria-pressed={by === k} onClick={() => setBy(k)}>{t(k === 'question' ? 'byQuestion' : 'byAttempt')}</Button>
              ))}
            </div>
          ) : null}
          {list.isPending ? <div className="grid gap-4" aria-busy="true"><Skeleton className="h-24" /><Skeleton className="h-24" /></div>
            : list.isError ? <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void list.refetch()}>{tc('retry')}</Button>}>{t('loadError')}</Alert>
              : groups.length === 0 ? <p className="text-sm text-fg-muted">{question ? t('emptyQuestion') : t('empty')}</p>
                : groups.map((g) => (
                  <GroupSection key={g.key} title={groupTitle(g)}>
                    {groupBy === 'question' ? <QuestionText row={g.first} locale={locale} /> : null}
                    {g.rows.map((r) => (
                      <AnswerCard key={`${r.attemptId}:${r.position}`} courseId={courseId} itemId={quiz.itemId} listQuestionId={questionId} row={r} title={cardTitle(g, r)}>
                        {groupBy === 'attempt' ? <QuestionText row={r} locale={locale} /> : null}
                      </AnswerCard>
                    ))}
                  </GroupSection>
                ))}
        </div>
      </DialogContent>
    </Dialog>
  );
}

function GroupSection({ title, children }: { title: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="grid gap-5">
      <h3 id={id} className="text-base font-semibold text-fg-primary">{title}</h3>
      {children}
    </section>
  );
}

/** El enunciado y, en un ensayo, la guía para quien califica. */
function QuestionText({ row, locale }: { row: ToGradeRow; locale: string }) {
  const t = useTranslations('quiz.grade');
  return (
    <div className="grid gap-4">
      <Markdown source={row.textMd} locale={locale} className="text-sm text-fg-default" />
      {row.graderInfoMd ? (
        <div className="grid gap-2 rounded-md bg-bg-sunken p-5 text-sm text-fg-default">
          <p className="font-semibold text-fg-primary">{t('graderInfo')}</p>
          <Markdown source={row.graderInfoMd} locale={locale} />
        </div>
      ) : null}
    </div>
  );
}

function AnswerCard({ courseId, itemId, listQuestionId, row, title, children }: {
  courseId: string; itemId: string; listQuestionId: string | null; row: ToGradeRow; title: string; children?: ReactNode;
}) {
  const t = useTranslations('quiz.grade');
  const te = useTranslations('quiz.errors');
  const f = useFormatter();
  const { toast } = useToast();
  const uid = useId();
  const grade = useGradeAnswer(courseId, itemId, listQuestionId);
  const n = (v: number) => f.number(v, { maximumFractionDigits: 2, useGrouping: false });
  const [points, setPoints] = useState(row.points != null ? n(row.points) : '');
  const [comment, setComment] = useState(row.comment ?? '');
  const [errors, setErrors] = useState<{ points?: string; comment?: string }>({});
  const [formError, setFormError] = useState<string | null>(null);
  const pointsRef = useRef<HTMLInputElement>(null);
  const commentRef = useRef<HTMLTextAreaElement>(null);
  const pointsError = t('errors.points', { max: n(row.pointsMax) });

  const show = (next: { points?: string; comment?: string }) => {
    setErrors(next);
    (next.points ? pointsRef : commentRef).current?.focus();
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (grade.isPending) return;
    setFormError(null);
    const parsed = parsePoints(points, row.pointsMax);
    const next = { points: parsed.kind === 'value' ? undefined : pointsError, comment: [...comment].length > MAX_COMMENT ? t('errors.comment') : undefined };
    if (next.points || next.comment || parsed.kind !== 'value') { show(next); return; }
    setErrors({});
    try {
      await grade.mutateAsync({ attemptId: row.attemptId, position: row.position, input: { points: parsed.value, comment: comment.trim() ? comment : null } });
      toast({ title: t('saved'), tone: 'success' });
    } catch (err) {
      const server = Object.fromEntries(fieldProblems(err).flatMap((p) => (p.field === 'points' ? [['points', pointsError]] : p.field === 'comment' ? [['comment', t('errors.comment')]] : [])));
      if (server.points || server.comment) show(server);
      else setFormError(isApiError(err) && err.code === 'CONFLICT' ? t('errors.inProgress') : quizErrorMessage(err, te, 'quiz'));
    }
  };

  return (
    <div role="group" aria-labelledby={`${uid}-h`} className="grid gap-5 rounded-lg border border-border-subtle bg-bg-surface p-6">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        <h4 id={`${uid}-h`} className="text-sm font-semibold text-fg-primary">{title}</h4>
        {row.points != null
          ? <Badge tone="success">{t('graded', { points: n(row.points), max: n(row.pointsMax) })}</Badge>
          : <Badge tone="warning">{t('pending')}</Badge>}
      </div>
      {children}
      <ReviewAnswer question={asQuestion(row)} staff />
      <form onSubmit={submit} noValidate className="grid gap-5">
        {formError ? <Alert tone="danger">{formError}</Alert> : null}
        <div className="grid gap-5 sm:grid-cols-[12rem_1fr]">
          <Field htmlFor={`${uid}-points`} label={t('points', { max: n(row.pointsMax) })} error={errors.points}>
            <Input ref={pointsRef} id={`${uid}-points`} inputMode="decimal" autoComplete="off" value={points} invalid={!!errors.points} onChange={(e) => setPoints(e.target.value)} />
          </Field>
          <Field htmlFor={`${uid}-comment`} label={t('comment')} help={t('commentHelp')} error={errors.comment}>
            <Textarea ref={commentRef} id={`${uid}-comment`} rows={2} value={comment} invalid={!!errors.comment} onChange={(e) => setComment(e.target.value)} />
          </Field>
        </div>
        <div><Button type="submit" size="sm" loading={grade.isPending}>{t('save')}</Button></div>
      </form>
    </div>
  );
}
