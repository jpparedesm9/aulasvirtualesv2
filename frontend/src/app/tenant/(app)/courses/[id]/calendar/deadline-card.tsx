'use client';
import { useLocale, useTranslations } from 'next-intl';
import { Badge, Link } from '@/components/ui';
import type { Deadline } from '@/lib/calendar/types';
import { formatTime } from './format';

/** Fecha límite de una tarea del aula o de una actividad del foro (solo lectura): hora, chip «Entrega» y enlace a la tarea o actividad. */
export function DeadlineCard({ deadline, timezone }: { deadline: Deadline; timezone: string }) {
  const t = useTranslations('calendar');
  const locale = useLocale();
  const assignment = deadline.kind === 'ASSIGNMENT';
  return (
    <article className="flex gap-5 rounded-xl border border-s-4 border-border-subtle border-s-status-warning bg-bg-surface p-6">
      <div className="grid w-20 shrink-0 content-start justify-items-center gap-2 rounded-lg bg-fill-subtle px-3 py-4 text-center">
        <time dateTime={deadline.at} className="text-base font-semibold tabular-nums text-fg-primary">{formatTime(deadline.at, locale, timezone)}</time>
        <Badge size="sm" tone="warning">{t('deadlineChip')}</Badge>
      </div>
      <div className="grid min-w-0 flex-1 content-start gap-2">
        <h4 className="break-words text-base font-semibold text-fg-primary">{deadline.title}</h4>
        <p className="text-sm text-fg-muted">{t(assignment ? 'deadlineAssignment' : 'deadlineActivity')}</p>
        <Link href={deadline.href} className="justify-self-start text-sm">{t(assignment ? 'goToAssignment' : 'goToActivity')}</Link>
      </div>
    </article>
  );
}
