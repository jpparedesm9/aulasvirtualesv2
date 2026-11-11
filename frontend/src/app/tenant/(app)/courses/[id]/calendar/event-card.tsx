'use client';
import { MapPin, Repeat, Video } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useDataSaver } from '@/components/app/data-saver';
import { Badge } from '@/components/ui';
import { recurrenceSummary } from '@/lib/calendar/recurrence';
import type { EventView } from '@/lib/calendar/types';
import { unitNumber, unitTitle } from '@/lib/material/blocks';
import { AttendanceButtons } from './attendance';
import { AddMenu, JoinLink, OwnerActions } from './event-actions';
import { formatTime } from './format';

/** Lugar del evento: «En línea» o «Presencial · dirección». El enlace de la sesión no se muestra: va en «Unirse». */
export function EventPlace({ event }: { event: EventView }) {
  const t = useTranslations('calendar');
  const online = event.locationKind === 'ONLINE';
  const Icon = online ? Video : MapPin;
  return (
    <p className="flex min-w-0 items-center gap-2 text-sm text-fg-muted">
      <Icon className="size-4 shrink-0" aria-hidden strokeWidth={1.75} />
      <span className="min-w-0 break-words">{online ? t('online') : [t('inPerson'), event.locationAddress].filter(Boolean).join(' · ')}</span>
    </p>
  );
}

/** «Se repite cada semana los martes…» (y «Modificado» si esta ocurrencia se editó aparte) de un evento con serie; nada si es suelto. */
export function EventRepeat({ event }: { event: EventView }) {
  const t = useTranslations('calendar');
  const locale = useLocale();
  if (!event.series) return null;
  // El día de inicio de la regla es el de la serie (en su zona), no el de esta ocurrencia: una desprendida en otro día no lo cambia.
  const startDay = event.series.startDate;
  return (
    <p className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 text-sm text-fg-muted">
      <Repeat className="size-4 shrink-0" aria-hidden strokeWidth={1.75} />
      <span className="min-w-0 break-words">{recurrenceSummary(event.series, startDay, t, locale)}</span>
      {event.detached ? <Badge size="sm">{t('recurrence.edited')}</Badge> : null}
    </p>
  );
}

/**
 * Curso del evento (con `showCourseName`) o «Institución» si es de la institución, «Unidad n · título» si pertenece a una unidad (solo
 * «Unidad n» si su título es genérico) y «Solo para {cohorte}» si se limita a una.
 */
export function EventOrigin({ event, showCourseName }: { event: EventView; showCourseName: boolean }) {
  const t = useTranslations('calendar');
  const tu = useTranslations('units');
  const origin = event.courseId === null ? <Badge size="sm" tone="accent">{t('institution')}</Badge> : showCourseName && event.courseName ? <Badge size="sm">{event.courseName}</Badge> : null;
  const section = event.section;
  const unit = section ? (unitTitle(section, tu).overline ? tu('unitBadge', { n: unitNumber(section), title: section.title }) : tu('unitN', { n: unitNumber(section) })) : null;
  return (
    <>
      {origin}
      {unit ? <Badge size="sm">{unit}</Badge> : null}
      {event.cohort ? <Badge size="sm">{t('cohortOnly', { name: event.cohort.name })}</Badge> : null}
      {event.group ? <Badge size="sm">{t('groupOnly', { name: event.group.name })}</Badge> : null}
    </>
  );
}

/**
 * Tarjeta de un evento en la lista del calendario: caja con la hora (en la zona del usuario) y la duración, título que abre el detalle,
 * lugar, autor, curso y acciones («Unirse» dentro de su ventana, «Añadir», y «Editar»/«Borrar» para quien puede editarlo).
 */
export function EventCard({ event, now, timezone, showCourseName, meetingsEnabled = false, onOpen }: { event: EventView; now: number; timezone: string; showCourseName: boolean; meetingsEnabled?: boolean; onOpen: (id: string) => void }) {
  const t = useTranslations('calendar');
  const locale = useLocale();
  // La portada es decorativa: con el ahorro de datos no se pinta (valor en vivo).
  const { active: saver } = useDataSaver();
  return (
    <article className="flex gap-5 rounded-xl border border-border-subtle bg-bg-surface p-6 transition-colors duration-150 hover:border-border-default">
      <div className="grid w-20 shrink-0 content-start justify-items-center gap-1 rounded-lg bg-fill-subtle px-3 py-4 text-center">
        <time dateTime={event.startsAt} className="text-base font-semibold tabular-nums text-fg-primary">{formatTime(event.startsAt, locale, timezone)}</time>
        <span className="text-xs text-fg-muted">{t('minutes', { count: event.durationMinutes })}</span>
      </div>
      <div className="grid min-w-0 flex-1 gap-3">
        <div className="flex flex-wrap items-center gap-3">
          <h4 className="min-w-0">
            <button type="button" onClick={() => onOpen(event.id)} className="break-words rounded-sm text-start text-base font-semibold text-fg-primary hover:underline focus-visible:focus-ring">{event.title}</button>
          </h4>
          <EventOrigin event={event} showCourseName={showCourseName} />
        </div>
        <EventPlace event={event} />
        <EventRepeat event={event} />
        <p className="text-xs text-fg-muted">{t('by', { name: event.createdBy.name })}</p>
        <AttendanceButtons event={event} />
        <div className="flex flex-wrap items-center gap-3">
          <JoinLink event={event} now={now} timezone={timezone} />
          <AddMenu event={event} />
          <OwnerActions event={event} timezone={timezone} meetingsEnabled={meetingsEnabled} />
        </div>
      </div>
      {/* Decorativa: el título ya dice de qué va. */}
      {event.coverUrl && !saver ? <img src={event.coverUrl} alt="" loading="lazy" className="hidden size-24 shrink-0 rounded-lg border border-border-subtle object-cover sm:block" /> : null}
    </article>
  );
}
