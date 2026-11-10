'use client';
import { Lock } from 'lucide-react';
import { useId } from 'react';
import { AppLink } from '@/components/ui/app-link';
import { useLocale, useTranslations } from 'next-intl';
import { Badge, ProgressBar } from '@/components/ui';
import type { MaterialSectionDto } from '@/lib/api/types';
import { COVER_CLASSES, type Cover } from '@/lib/courses/cover';
import { unitTitle } from '@/lib/material/blocks';
import { LinkPendingReporter } from '@/lib/nav/link-pending';
import { cn } from '@/lib/utils/cn';
import type { UnitState } from './unit-state';

export interface UnitCardProps {
  section: MaterialSectionDto;
  state: UnitState;
  percent: number | null;
  /** La única línea de contexto (`unitContext`). */
  context: string | null;
  /** `null`: la tarjeta no es un enlace (unidad bloqueada). */
  href: string | null;
  cover: Cover;
  /** Solo en la vista de editor: estado de publicación de la unidad. */
  badge?: 'DRAFT' | 'SCHEDULED';
  /** Zona del usuario para la fecha de apertura. */
  timezone: string;
}

/**
 * Tarjeta de una unidad: franja de color, «UNIDAD n», título, una línea de contexto, barra de progreso y el estado en texto
 * (nunca solo color). Toda la tarjeta es un único enlace; la bloqueada, atenuada, no lo es.
 */
export function UnitCard({ section, state, percent, context, href, cover, badge, timezone }: UnitCardProps) {
  const t = useTranslations('units');
  const overlineId = useId();
  const headingId = useId();
  const badgeId = useId();
  const stateId = useId();
  const locale = useLocale();
  const { heading, overline } = unitTitle(section, t);
  const locked = state === 'locked';
  const pct = percent === null ? '' : new Intl.NumberFormat(locale, { style: 'percent' }).format(percent / 100);
  const opens = locked && section.publishAt
    ? t('opensOn', { date: new Intl.DateTimeFormat(locale, { timeZone: timezone, day: 'numeric', month: 'short' }).format(new Date(section.publishAt)) })
    : null;
  const stateText = {
    done: `${t('state.done')} · ${pct}`,
    inProgress: `${t('state.inProgress')} · ${pct}`,
    available: t('state.available'),
    locked: opens ? `${t('state.locked')} · ${opens}` : t('state.locked'),
    untracked: null,
  }[state];

  const body = (
    <>
      <div aria-hidden className={cn('h-1.5 bg-gradient-to-r', COVER_CLASSES[cover], locked && 'opacity-40 grayscale')} />
      <div className="flex flex-1 flex-col gap-3 p-6">
        {overline || badge ? (
          <div className="flex items-center justify-between gap-3">
            {overline ? <p id={overlineId} className="text-2xs font-semibold uppercase tracking-wide text-fg-muted">{overline}</p> : <span />}
            {badge ? <Badge id={badgeId} size="sm" tone={badge === 'DRAFT' ? 'neutral' : 'info'}>{t(`badge.${badge}`)}</Badge> : null}
          </div>
        ) : null}
        <h3 id={headingId} className={cn('text-base font-semibold tracking-tight', locked ? 'text-fg-muted' : 'text-fg-primary')}>{heading}</h3>
        {context ? <p className="text-sm text-fg-muted">{context}</p> : null}
        {percent !== null || stateText ? (
          <div className="mt-auto grid gap-2 pt-2">
            {percent !== null ? <ProgressBar value={percent} tone={state === 'done' ? 'success' : 'accent'} label={heading} /> : null}
            {stateText ? (
              <p id={stateId} className="flex items-center gap-1.5 text-xs font-medium text-fg-default">
                {locked ? <Lock className="size-icon-sm" aria-hidden strokeWidth={1.75} /> : null}
                {stateText}
              </p>
            ) : null}
          </div>
        ) : null}
      </div>
    </>
  );
  // El nombre del enlace es «UNIDAD n» + título; el estado y la insignia de borrador/programada se anuncian como descripción, no se pierden.
  const describedBy = [badge ? badgeId : null, stateText ? stateId : null].filter(Boolean).join(' ') || undefined;
  const frame = 'flex h-full flex-col overflow-hidden rounded-xl shadow-xs ring-1 ring-inset ring-border-subtle';
  return (
    <li className="flex">
      {href ? (
        <AppLink href={href} aria-labelledby={overline ? `${overlineId} ${headingId}` : headingId} aria-describedby={describedBy} className={cn(frame, 'w-full bg-bg-surface transition-[transform,box-shadow] duration-150 hover:-translate-y-0.5 hover:shadow-lg focus-visible:focus-ring motion-reduce:hover:translate-y-0')}>
          {body}
          <LinkPendingReporter />
        </AppLink>
      ) : (
        <div className={cn(frame, 'w-full bg-bg-sunken')}>{body}</div>
      )}
    </li>
  );
}
