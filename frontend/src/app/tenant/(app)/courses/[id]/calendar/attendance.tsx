'use client';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Button, Checkbox, useToast } from '@/components/ui';
import { isApiError } from '@/lib/api/problem';
import { useRespond } from '@/lib/calendar/hooks';
import type { AttendanceStatus, EventView } from '@/lib/calendar/types';

/**
 * «Asistiré» / «No asistiré» con los totales. Son botones de alternancia (`aria-pressed`): pulsar la respuesta marcada la retira. Sin
 * `canRespond` (quien mira no es de la audiencia o el evento terminó) solo se ven los totales, y nada si además no hay respuestas. En
 * una ocurrencia de una serie, «También para las siguientes» manda `scope=ALL`.
 */
export function AttendanceButtons({ event }: { event: EventView }) {
  const t = useTranslations('calendar.attendance');
  const te = useTranslations('errors');
  const { toast } = useToast();
  const respond = useRespond();
  const [alsoNext, setAlsoNext] = useState(false);
  const checkboxId = useId();
  if (!event.attendance) return null; // backend anterior (reversión) o pestaña vieja: sin bloque de asistencia
  const { going, notGoing, mine, canRespond } = event.attendance;
  const totals = going + notGoing > 0 ? <p className="text-sm text-fg-muted">{t('totals', { going, notGoing })}</p> : null;
  if (!canRespond) return totals;
  const choose = (status: AttendanceStatus) => {
    if (respond.isPending) return; // aria-disabled no bloquea el clic: se ignora mientras hay una petición en curso
    respond.mutate(
      { id: event.id, status: mine === status ? null : status, scope: event.series && alsoNext ? 'ALL' : 'THIS' },
      { onSuccess: () => setAlsoNext(false), onError: (err) => toast({ title: isApiError(err) && err.code === 'EVENT_ATTENDANCE_CLOSED' ? t('closed') : te('generic'), tone: 'danger' }) },
    );
  };
  const option = (status: AttendanceStatus, label: string) => (
    <Button size="sm" variant={mine === status ? 'primary' : 'secondary'} aria-pressed={mine === status} aria-disabled={respond.isPending} onClick={() => choose(status)}>
      {label}
    </Button>
  );
  return (
    <div className="grid gap-3">
      <div role="group" aria-label={t('label', { title: event.title })} className="flex flex-wrap items-center gap-3">
        {option('GOING', t('going'))}
        {option('NOT_GOING', t('notGoing'))}
        {totals}
      </div>
      {event.series ? <Checkbox id={checkboxId} checked={alsoNext} onCheckedChange={setAlsoNext} label={t('alsoNext')} /> : null}
    </div>
  );
}
