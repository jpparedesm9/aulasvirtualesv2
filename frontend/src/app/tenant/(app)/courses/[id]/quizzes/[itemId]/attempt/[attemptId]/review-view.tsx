'use client';
import { CircleCheck, CircleDashed, CircleX, Clock } from 'lucide-react';
import { useFormatter, useLocale, useTranslations } from 'next-intl';
import { useEffect, useId, useRef, type ReactNode } from 'react';
import { Alert, Badge, Link } from '@/components/ui';
import { learnHref } from '@/lib/material/classroom';
import type { AttemptDto, AttemptOption, AttemptOutcome, AttemptQuestion, QuizResponse } from '@/lib/quiz/types';
import { Markdown } from '@/lib/site/markdown';
import { QuestionImages, questionNumbers } from './question-renderers';

/** Por qué se ve la revisión: el aviso que la encabeza. */
export type AttemptNotice = 'submitted' | 'timeUp' | 'closed' | 'readOnly' | 'timeUpOffline';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
const OUTCOME: Record<AttemptOutcome, { tone: 'success' | 'warning' | 'danger' | 'neutral'; Icon: typeof CircleCheck }> = {
  correct: { tone: 'success', Icon: CircleCheck },
  partial: { tone: 'warning', Icon: CircleDashed },
  incorrect: { tone: 'danger', Icon: CircleX },
  needsGrading: { tone: 'neutral', Icon: Clock },
};

/**
 * La revisión del intento: la misma pantalla en solo lectura. Muestra solo lo que llegó (el servidor ya aplicó las opciones de revisión del
 * momento): la nota y los puntos, el acierto (con texto, no solo color), la respuesta correcta y la retroalimentación. `focusHeading`:
 * al llegar desde el envío, el foco va al título.
 */
export function ReviewView({ courseId, itemId, attempt, notice = null, focusHeading = false }: {
  courseId: string; itemId: string; attempt: AttemptDto; notice?: AttemptNotice | null; focusHeading?: boolean;
}) {
  const t = useTranslations('quiz.attempt');
  const tr = useTranslations('quiz.attempt.review');
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { if (focusHeading) heading.current?.focus(); }, [focusHeading]);
  const numbers = questionNumbers(attempt);
  // Enviado al vencer (también cuando el servidor lo envió al leerlo): se explica aunque se abra después.
  const timedOut = attempt.deadlineAt && attempt.submittedAt && Date.parse(attempt.submittedAt) >= Date.parse(attempt.deadlineAt);
  const shown = notice ?? (timedOut ? 'timeUp' : null);
  const ordered = orderedQuestions(attempt);

  return (
    <div className="grid gap-8">
      <header className="grid gap-4">
        <h1 ref={heading} tabIndex={-1} className="text-2xl font-semibold tracking-tight text-fg-primary focus:outline-none">
          {attempt.preview ? t('previewTitle') : tr('title', { number: attempt.number })}
        </h1>
        {shown ? <Alert tone={shown === 'submitted' ? 'success' : 'info'}>{t(`notice.${shown}`)}</Alert> : null}
        <ReviewSummary attempt={attempt} />
      </header>

      {ordered.map((q) => <ReviewQuestion key={q.position} question={q} number={numbers.get(q.position)} />)}

      <div><Link href={learnHref(courseId, { item: itemId })} variant="button" buttonVariant="secondary">{tr('back')}</Link></div>
    </div>
  );
}

/** Las preguntas del intento en el orden de sus páginas. */
export const orderedQuestions = (attempt: AttemptDto) =>
  attempt.pages.flat().map((p) => attempt.questions.find((q) => q.position === p)).filter((q): q is AttemptQuestion => Boolean(q));

/** El resumen del intento: estado, envío y, si llegan, la nota y los puntos. La usa también la vista del intento del personal. */
export function ReviewSummary({ attempt }: { attempt: AttemptDto }) {
  const tr = useTranslations('quiz.attempt.review');
  const ts = useTranslations('quiz.student.state');
  const f = useFormatter();
  const n = (v: number) => f.number(v, { maximumFractionDigits: 2 });
  const summary: Array<[string, ReactNode]> = [[tr('state'), ts(attempt.state)]];
  if (attempt.submittedAt) summary.push([tr('submittedAt'), f.dateTime(new Date(attempt.submittedAt), { dateStyle: 'long', timeStyle: 'short' })]);
  if (attempt.grade != null && attempt.maxPoints != null) summary.push([tr('grade'), tr('of', { value: n(attempt.grade), max: n(attempt.maxPoints) })]);
  if (attempt.rawPoints != null && attempt.rawMax != null) summary.push([tr('points'), tr('of', { value: n(attempt.rawPoints), max: n(attempt.rawMax) })]);
  return (
    <dl aria-label={tr('summary')} className="grid gap-x-8 gap-y-2 rounded-lg border border-border-subtle bg-bg-surface p-5 text-sm sm:grid-cols-[auto_1fr]">
      {summary.map(([label, value]) => (
        <div key={label} className="contents">
          <dt className="text-fg-muted">{label}</dt>
          <dd className="font-medium text-fg-primary">{value}</dd>
        </div>
      ))}
    </dl>
  );
}

/**
 * Una pregunta de la revisión. `level`: el nivel de su título (3 dentro de un diálogo, cuyo título es el 2); `staff`: la mira el personal
 * («Su respuesta» en vez de «Tu respuesta»). La usa también la vista del intento en los resultados del personal.
 */
export function ReviewQuestion({ question: q, number, level = 2, staff = false }: { question: AttemptQuestion; number?: number; level?: 2 | 3; staff?: boolean }) {
  const t = useTranslations('quiz.attempt');
  const tr = useTranslations('quiz.attempt.review');
  const f = useFormatter();
  const locale = useLocale();
  const id = useId();
  const H = level === 2 ? 'h2' : 'h3';
  if (q.type === 'DESCRIPTION') {
    return (
      <section aria-labelledby={`${id}-h`} className="grid gap-4 rounded-lg bg-bg-sunken p-6">
        <H id={`${id}-h`} className="text-base font-semibold text-fg-primary">{t('info')}</H>
        <Markdown source={q.textMd} locale={locale} className="text-sm text-fg-default" />
        <QuestionImages images={q.images} />
      </section>
    );
  }
  const outcome = q.outcome ? OUTCOME[q.outcome] : null;
  return (
    <section aria-labelledby={`${id}-h`} className="grid gap-5 rounded-lg border border-border-subtle bg-bg-surface p-6">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        <H id={`${id}-h`} className="text-base font-semibold text-fg-primary">{t('question', { number: number ?? q.position })}</H>
        {outcome ? <Badge tone={outcome.tone}><outcome.Icon {...ICON} className="size-icon-sm" />{tr(`outcome.${q.outcome}`)}</Badge> : null}
        {q.points != null ? <span className="ml-auto text-sm font-medium tabular-nums text-fg-primary">{tr('questionPoints', { points: f.number(q.points, { maximumFractionDigits: 2 }), max: f.number(q.pointsMax, { maximumFractionDigits: 2 }) })}</span> : null}
      </div>
      <Markdown source={q.textMd} locale={locale} className="text-sm text-fg-default" />
      <QuestionImages images={q.images} />
      <ReviewAnswer question={q} staff={staff} />
      {q.feedbackMd ? <Feedback title={tr('feedback')}><Markdown source={q.feedbackMd} locale={locale} /></Feedback> : null}
      {q.generalFeedbackMd ? <Feedback title={tr('generalFeedback')}><Markdown source={q.generalFeedbackMd} locale={locale} /></Feedback> : null}
      {q.comment ? <Feedback title={tr('comment')}><p className="whitespace-pre-wrap">{q.comment}</p></Feedback> : null}
    </section>
  );
}

function Feedback({ title, children }: { title: string; children: ReactNode }) {
  return (
    <div className="grid gap-2 rounded-md bg-bg-sunken p-5 text-sm text-fg-default">
      <p className="font-semibold text-fg-primary">{title}</p>
      {children}
    </div>
  );
}

const textOfOption = (list: AttemptOption[] | undefined, id: string | undefined) => (id ? list?.find((o) => o.id === id)?.text : undefined);

/**
 * La respuesta propia en texto y, si la revisión lo deja ver, la correcta. `staff`: la mira el personal («Su elección»). La usa también
 * la lista de respuestas por calificar.
 */
export function ReviewAnswer({ question: q, staff = false }: { question: AttemptQuestion; staff?: boolean }) {
  const t = useTranslations('quiz.attempt');
  const tr = useTranslations('quiz.attempt.review');
  const mineKey = (k: 'yourChoice' | 'yourMatch' | 'yourOrder') => (staff ? `staff.${k}` as const : k);
  const r = q.response ?? null;
  const right = q.rightAnswer ?? null;
  const muted = 'text-sm text-fg-muted';

  if (q.type === 'SINGLE_CHOICE' || q.type === 'MULTI_CHOICE') {
    const mine = new Set(r?.type === 'chosen' ? r.optionIds : []);
    const correct = new Set(right?.type === 'chosen' ? right.optionIds : []);
    return (
      <div className="grid gap-2">
        {mine.size === 0 ? <p className={muted}>{tr('unanswered')}</p> : null}
        <ul className="grid gap-2 text-sm">
          {(q.options ?? []).map((o) => (
            <li key={o.id} className="flex flex-wrap items-baseline gap-x-3 gap-y-1 rounded-md border border-border-subtle px-4 py-3">
              <span className="text-fg-primary">{o.text}</span>
              {mine.has(o.id) ? <Badge size="sm" tone="accent">{tr(mineKey('yourChoice'))}</Badge> : null}
              {correct.has(o.id) ? <Badge size="sm" tone="success">{tr('rightChoice')}</Badge> : null}
            </li>
          ))}
        </ul>
      </div>
    );
  }
  if (q.type === 'TRUE_FALSE') {
    const label = (x: QuizResponse | null) => (x?.type === 'bool' ? t(`input.${x.value ? 'true' : 'false'}`) : null);
    return <Plain mine={label(r)} right={label(right)} staff={staff} />;
  }
  if (q.type === 'SHORT_ANSWER' || q.type === 'NUMERICAL') {
    const text = (x: QuizResponse | null) => (x?.type === 'text' && x.value.trim() ? x.value : null);
    return <Plain mine={text(r)} right={text(right)} staff={staff} />;
  }
  if (q.type === 'ESSAY') {
    const text = r?.type === 'text' && r.value.trim() ? r.value : null;
    return text ? <p className="whitespace-pre-wrap rounded-md border border-border-subtle p-4 text-sm text-fg-primary">{text}</p> : <p className={muted}>{tr('unanswered')}</p>;
  }
  if (q.type === 'MATCHING') {
    const mine = r?.type === 'matched' ? r.pairIdToAnswer : {};
    const correct = right?.type === 'matched' ? right.pairIdToAnswer : null;
    return (
      <div className="grid gap-2">
        {Object.keys(mine).length === 0 ? <p className={muted}>{tr('unanswered')}</p> : null}
        <table className="w-full text-left text-sm">
          <thead className="text-fg-muted">
            <tr><th scope="col" className="py-2 pr-4 font-medium">{tr('prompt')}</th><th scope="col" className="py-2 pr-4 font-medium">{tr(mineKey('yourMatch'))}</th>{correct ? <th scope="col" className="py-2 font-medium">{tr('rightMatch')}</th> : null}</tr>
          </thead>
          <tbody>
            {(q.options ?? []).map((p) => (
              <tr key={p.id} className="border-t border-border-subtle align-top">
                <th scope="row" className="py-2 pr-4 font-normal text-fg-primary">{p.text}</th>
                <td className="py-2 pr-4 text-fg-primary">{textOfOption(q.answers, mine[p.id]) ?? tr('noMatch')}</td>
                {correct ? <td className="py-2 text-fg-primary">{textOfOption(q.answers, correct[p.id]) ?? tr('noMatch')}</td> : null}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    );
  }
  if (q.type === 'ORDERING') {
    const list = (x: QuizResponse | null) => (x?.type === 'ordered' ? x.itemIds.map((id) => textOfOption(q.options, id)).filter(Boolean) as string[] : null);
    const mine = list(r);
    const correct = list(right);
    return (
      <div className="grid gap-4 text-sm sm:grid-cols-2">
        <OrderList title={tr(mineKey('yourOrder'))} items={mine} empty={tr('unanswered')} />
        {correct ? <OrderList title={tr('rightOrder')} items={correct} /> : null}
      </div>
    );
  }
  return null;
}

function OrderList({ title, items, empty }: { title: string; items: string[] | null; empty?: string }) {
  const id = useId();
  return (
    <div className="grid gap-2">
      <p id={id} className="font-medium text-fg-muted">{title}</p>
      {items ? <ol aria-labelledby={id} className="list-decimal space-y-1 ps-6 text-fg-primary">{items.map((x, i) => <li key={i}>{x}</li>)}</ol> : <p className="text-fg-muted">{empty}</p>}
    </div>
  );
}

function Plain({ mine, right, staff }: { mine: string | null; right: string | null; staff: boolean }) {
  const tr = useTranslations('quiz.attempt.review');
  return (
    <div className="grid gap-1 text-sm">
      <p className={mine ? 'text-fg-primary' : 'text-fg-muted'}>{mine ? tr(staff ? 'staff.yourAnswer' : 'yourAnswer', { answer: mine }) : tr('unanswered')}</p>
      {right ? <p className="text-fg-primary">{tr('rightAnswer', { answer: right })}</p> : null}
    </div>
  );
}
