'use client';
import { CirclePlay, MapPin, Plus } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, Link } from '@/components/ui';
import type { MaterialItemDto } from '@/lib/api/types';
import type { EventView } from '@/lib/calendar/types';
import { learnHref } from '@/lib/material/classroom';
import { JoinLink } from '../../calendar/event-actions';
import { dayHeading, formatTime } from '../../calendar/format';
import { LazyEventDialog } from '../../calendar/lazy';
import { BlockShell } from './block-card';

export interface LiveBlockProps {
  courseId: string;
  sectionId: string;
  /** Eventos del calendario del curso; aquí se quedan los de esta unidad que aún no terminaron. */
  events: readonly EventView[];
  /** Ítems del apartado «Clases síncronas» que son vídeos (las grabaciones publicadas). */
  recordings: readonly MaterialItemDto[];
  /** «Ahora» fijo de la página: decide qué clase es la próxima y si «Unirse» está abierto. */
  now: number;
  timezone: string;
  /** Ofrece «Nueva clase» con la unidad preseleccionada. */
  canEdit: boolean;
  meetingsEnabled: boolean;
  /** Quien edita abre las grabaciones en el aula en vista previa. */
  preview: boolean;
  className?: string;
}

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;
/** Clases que se listan bajo la próxima. */
const MORE = 3;

/**
 * Tarjeta «Clases síncronas»: la próxima clase de la unidad en grande (fecha y hora en la zona del usuario, dirección si es presencial y
 * «Unirse» con la misma ventana que el calendario), hasta tres siguientes, las grabaciones (cada una abre el aula), «Ver en el calendario»
 * y, para quien edita, «Nueva clase».
 */
export function LiveBlock({ courseId, sectionId, events, recordings, now, timezone, canEdit, meetingsEnabled, preview, className }: LiveBlockProps) {
  const t = useTranslations('units');
  const locale = useLocale();
  const [creating, setCreating] = useState(false);
  const [next, ...rest] = events
    .filter((e) => e.section?.id === sectionId && Date.parse(e.endsAt) >= now)
    .sort((a, b) => Date.parse(a.startsAt) - Date.parse(b.startsAt));
  const later = rest.slice(0, MORE);
  const shortDay = new Intl.DateTimeFormat(locale, { timeZone: timezone, weekday: 'short', day: 'numeric', month: 'short' });
  const time = (iso: string) => formatTime(iso, locale, timezone);

  return (
    <BlockShell block="LIVE" className={className}>
      <div className="flex flex-1 flex-col gap-5 px-2 py-2">
        {next ? (
          <div className="grid gap-2">
            <h3 className="text-base font-semibold tracking-tight text-fg-primary">{next.title}</h3>
            <p className="text-sm text-fg-default">{`${dayHeading(next.startsAt, locale, timezone)} · ${time(next.startsAt)}–${time(next.endsAt)}`}</p>
            {next.locationKind === 'IN_PERSON' && next.locationAddress ? (
              <p className="flex items-center gap-1.5 text-sm text-fg-muted"><MapPin className="size-icon-sm shrink-0" {...ICON} />{next.locationAddress}</p>
            ) : null}
            <div className="flex flex-wrap items-center gap-3 empty:hidden"><JoinLink event={next} now={now} timezone={timezone} /></div>
          </div>
        ) : null}
        {later.length > 0 ? (
          <ul role="list" className="grid gap-2 border-t border-border-subtle pt-4 text-sm">
            {later.map((e) => (
              <li key={e.id} className="flex items-baseline justify-between gap-3">
                <span className="min-w-0 truncate text-fg-default">{e.title}</span>
                <span className="shrink-0 text-xs tabular-nums text-fg-muted">{`${shortDay.format(new Date(e.startsAt))} · ${time(e.startsAt)}`}</span>
              </li>
            ))}
          </ul>
        ) : null}
        {recordings.length > 0 ? (
          <div className="grid gap-2">
            <h3 className="text-sm font-semibold text-fg-primary">{t('recordings', { count: recordings.length })}</h3>
            <ul role="list" className="grid gap-1.5">
              {recordings.map((r) => (
                <li key={r.id} className="flex items-center gap-2 text-sm">
                  <CirclePlay className="size-icon-sm shrink-0 text-fg-muted" {...ICON} />
                  <Link href={learnHref(courseId, { item: r.id, preview })} className="truncate">{r.title}</Link>
                </li>
              ))}
            </ul>
          </div>
        ) : null}
        {!next && recordings.length === 0 ? <p className="text-sm text-fg-muted">{t('noClasses')}</p> : null}
        <div className="mt-auto flex flex-wrap items-center justify-between gap-3 pt-1">
          <Link href={`/courses/${encodeURIComponent(courseId)}?tab=calendar`} className="text-sm">{t('viewCalendar')}</Link>
          {canEdit ? <Button variant="secondary" size="sm" leading={<Plus className="size-icon-sm" {...ICON} />} onClick={() => setCreating(true)}>{t('newClass')}</Button> : null}
        </div>
      </div>
      {creating ? (
        <LazyEventDialog courseId={courseId} defaultTimezone={timezone} meetingsEnabled={meetingsEnabled} initialSection={sectionId}
          onClose={() => setCreating(false)} onSaved={() => setCreating(false)} />
      ) : null}
    </BlockShell>
  );
}
