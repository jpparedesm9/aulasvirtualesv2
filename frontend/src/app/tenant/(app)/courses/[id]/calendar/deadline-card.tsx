'use client';
import { useLocale, useTranslations } from 'next-intl';
import { Badge, Link } from '@/components/ui';
import type { Deadline } from '@/lib/calendar/types';
import { formatTime } from './format';

/** Los textos de cada tipo: el chip, qué es y el enlace. */
const TEXTS = {
  ASSIGNMENT: ['deadlineChip', 'deadlineAssignment', 'goToAssignment'],
  ACTIVITY: ['deadlineChip', 'deadlineActivity', 'goToActivity'],
  QUIZ: ['deadlineChipClose', 'deadlineQuiz', 'goToQuiz'],
  SCORM: ['deadlineChipClose', 'deadlineScorm', 'goToScorm'],
} as const;

/** El chip de una fecha límite según su tipo: «Entrega» (tarea, actividad del foro) o «Cierre» (cuestionario, paquete SCORM). */
export function deadlineChipKey(kind: Deadline['kind']): (typeof TEXTS)[keyof typeof TEXTS][0] {
  return (TEXTS[kind] ?? TEXTS.ACTIVITY)[0];
}

/**
 * Fecha límite de una tarea del aula, de una actividad del foro o el cierre de un cuestionario o de un paquete SCORM (solo lectura): hora, chip («Entrega» o
 * «Cierre») y enlace a la tarea, la actividad, el cuestionario o el paquete.
 */
export function DeadlineCard({ deadline, timezone }: { deadline: Deadline; timezone: string }) {
  const t = useTranslations('calendar');
  const locale = useLocale();
  // Un tipo nuevo del servidor que esta versión aún no conoce se muestra como una actividad.
  const [chip, what, go] = TEXTS[deadline.kind] ?? TEXTS.ACTIVITY;
  return (
    <article className="flex gap-5 rounded-xl border border-s-4 border-border-subtle border-s-status-warning bg-bg-surface p-6">
      <div className="grid w-20 shrink-0 content-start justify-items-center gap-2 rounded-lg bg-fill-subtle px-3 py-4 text-center">
        <time dateTime={deadline.at} className="text-base font-semibold tabular-nums text-fg-primary">{formatTime(deadline.at, locale, timezone)}</time>
        <Badge size="sm" tone="warning">{t(chip)}</Badge>
      </div>
      <div className="grid min-w-0 flex-1 content-start gap-2">
        <h4 className="break-words text-base font-semibold text-fg-primary">{deadline.title}</h4>
        <p className="text-sm text-fg-muted">{t(what)}</p>
        <Link href={deadline.href} className="justify-self-start text-sm">{t(go)}</Link>
      </div>
    </article>
  );
}
