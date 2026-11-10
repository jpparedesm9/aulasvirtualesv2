'use client';
import { CalendarSync, ChevronDown, Plus } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useEffect, useMemo, useState } from 'react';
import { Alert, Button, EmptyState, Link, Skeleton } from '@/components/ui';
import { useCalendarRange } from '@/lib/calendar/hooks';
import type { Deadline, EventView } from '@/lib/calendar/types';
import { isoToZonedLocal, zoneOffsetLabel } from '@/lib/calendar/zoned';
import { cn } from '@/lib/utils/cn';
import { DeadlineCard } from './deadline-card';
import { EventCard } from './event-card';
import { EventDetailDialog } from './event-detail-dialog';
import { AHEAD_DAYS, PAST_DAYS, TICK_MS, addDays, dayHeading, dayKey, startOfDay } from './format';
import { LazyEventDialog, LazyMonthView } from './lazy';
import { MiniCalendar } from './mini-calendar';
import { gridRange, monthOf } from './month';
import { type CalendarView, useCalendarView } from './use-calendar-view';
import { useOpenEvent } from './use-open-event';

type Filter = 'UPCOMING' | 'DEADLINES';
const FILTERS: readonly Filter[] = ['UPCOMING', 'DEADLINES'];
type Entry = { kind: 'EVENT'; at: string; e: EventView } | { kind: 'DEADLINE'; at: string; d: Deadline };

// Viven en `format.ts` (la rejilla de unidades los usa sin arrastrar el calendario a su chunk); se reexportan para quien los busque aquí.
export { AHEAD_DAYS, PAST_DAYS };

export interface CalendarTabProps {
  /** Sin curso: el calendario de toda la institución. */
  courseId?: string;
  /** Puede crear eventos («Nuevo evento»). */
  canEdit: boolean;
  /** Zona del usuario: agrupa por día y pinta las horas en ella (no en la del navegador). */
  timezone: string;
  /** Muestra el curso de cada evento (el calendario de la institución). */
  showCourseName?: boolean;
  /** Instante fijo de «ahora» (pruebas); sin él, el reloj real refrescado cada minuto. */
  now?: number;
  /** Si se da, la columna lateral ofrece «Suscribirse» (el calendario de la institución); el diálogo es de quien lo pasa. */
  onSubscribe?: () => void;
}

const VIEWS: readonly CalendarView[] = ['agenda', 'month'];

const chipClass = (active: boolean) => cn('inline-flex min-h-control-sm shrink-0 items-center whitespace-nowrap rounded-full border px-5 text-sm font-medium transition-colors duration-150 focus-visible:focus-ring',
  active ? 'border-fill-strong bg-fill-strong text-fg-on-strong' : 'border-border-default bg-bg-surface text-fg-muted hover:bg-fill-subtle hover:text-fg-primary');

/** Chips de filtro, como los del muro. */
function FilterChips({ value, onChange }: { value: Filter; onChange: (next: Filter) => void }) {
  const t = useTranslations('calendar');
  return (
    <div role="group" aria-label={t('filterLabel')} className="flex gap-2">
      {FILTERS.map((f) => (
        <button key={f} type="button" aria-pressed={value === f} onClick={() => onChange(f)} className={chipClass(value === f)}>
          {t(f === 'UPCOMING' ? 'upcoming' : 'deadlines')}
        </button>
      ))}
    </div>
  );
}

/** Conmutador «Agenda / Mes», con el mismo aspecto que los chips de filtro. */
function ViewToggle({ value, onChange }: { value: CalendarView; onChange: (next: CalendarView) => void }) {
  const t = useTranslations('calendar.view');
  return (
    <div role="group" aria-label={t('label')} className="flex gap-2">
      {VIEWS.map((v) => (
        <button key={v} type="button" aria-pressed={value === v} onClick={() => onChange(v)} className={chipClass(value === v)}>
          {t(v === 'agenda' ? 'agenda' : 'month')}
        </button>
      ))}
    </div>
  );
}

/**
 * Pestaña «Calendario» de la ficha del curso (y, sin `courseId`, el calendario de la institución): eventos y entregas desde hoy hasta 60
 * días, agrupados por día en la zona del usuario; el detalle de un evento se abre en un diálogo con `?evento=ID`.
 */
export function CalendarTab({ courseId, canEdit, timezone, showCourseName = false, now: fixedNow, onSubscribe }: CalendarTabProps) {
  const t = useTranslations('calendar');
  const tc = useTranslations('common');
  const locale = useLocale();
  const [tick, setTick] = useState(() => Date.now());
  useEffect(() => {
    if (fixedNow !== undefined) return;
    const id = window.setInterval(() => setTick(Date.now()), TICK_MS);
    return () => window.clearInterval(id);
  }, [fixedNow]);
  const now = fixedNow ?? tick;
  const [filter, setFilter] = useState<Filter>('UPCOMING');
  const [past, setPast] = useState(false);
  const [creating, setCreating] = useState(false);
  const [picking, setPicking] = useState(false);
  const detail = useOpenEvent();
  const { view, setView } = useCalendarView();

  const today = isoToZonedLocal(new Date(now).toISOString(), timezone).slice(0, 10);
  // El mes visible vive aquí (no en la dirección) y arranca en el de hoy; la vista de mes lo mueve con sus botones.
  const [month, setMonth] = useState(() => monthOf(today));
  // Día elegido en el minicalendario (o en la cuadrícula): la agenda empieza en él y el mes lo marca. Sin elegir, hoy.
  const [picked, setPicked] = useState<string | null>(null);
  const anchor = picked ?? today;
  const pickDay = (day: string) => {
    setPicked(day);
    setPast(false);
    setMonth(monthOf(day));
  };
  const isMonth = view === 'month';
  const grid = gridRange(month, timezone);
  const from = isMonth ? grid.from : startOfDay(addDays(anchor, past ? -PAST_DAYS : 0), timezone);
  const to = isMonth ? grid.to : startOfDay(addDays(anchor, AHEAD_DAYS), timezone);
  const range = useCalendarRange(from, to, courseId);
  // En el mes, el mismo filtro que en la agenda: «Entregas» deja solo las entregas.
  const monthEvents = useMemo(() => (filter === 'DEADLINES' ? [] : range.data?.events ?? []), [range.data, filter]);
  const monthDeadlines = range.data?.deadlines ?? [];
  const meetingsEnabled = range.data?.meetingsEnabled ?? false;

  const days = useMemo(() => {
    const data = range.data;
    if (!data) return [];
    const entries: Entry[] = [
      ...(filter === 'DEADLINES' ? [] : data.events.map((e): Entry => ({ kind: 'EVENT', at: e.startsAt, e }))),
      ...data.deadlines.map((d): Entry => ({ kind: 'DEADLINE', at: d.at, d })),
    ].sort((a, b) => Date.parse(a.at) - Date.parse(b.at));
    const groups = new Map<string, Entry[]>();
    for (const entry of entries) {
      const key = dayKey(entry.at, timezone);
      groups.set(key, [...(groups.get(key) ?? []), entry]);
    }
    return [...groups].map(([key, list]) => ({ key, heading: dayHeading(list[0]!.at, locale, timezone), list }));
  }, [range.data, filter, timezone, locale]);

  return (
    <div className="grid gap-6">
      <h2 className="sr-only">{t('title')}</h2>
      {timezone === 'UTC' ? <Alert tone="info">{t('zoneHint')} <Link href="/profile">{t('zoneHintLink')}</Link></Alert> : null}
      <div className="grid gap-6 lg:grid-cols-[var(--calendar-side-width,17rem)_minmax(0,1fr)] lg:items-start lg:gap-8">
        {/* Columna de controles a la izquierda, como Google Calendar: se lee antes que la vista y, en móvil, queda arriba. */}
        <aside aria-label={t('side.label')} className="grid gap-5 lg:sticky lg:top-[calc(var(--topbar-height)+1.75rem)]">
          {canEdit ? <Button size="lg" className="w-full lg:w-auto lg:justify-self-start" leading={<Plus className="size-icon" aria-hidden strokeWidth={1.75} />} onClick={() => setCreating(true)}>{t('newEvent')}</Button> : null}
          <div className="grid gap-3">
            <button type="button" aria-expanded={picking} aria-controls="calendar-mini" onClick={() => setPicking((v) => !v)}
              className="inline-flex h-control items-center justify-between rounded-lg border border-border-default bg-bg-surface px-4 text-sm font-medium text-fg-primary focus-visible:focus-ring lg:hidden">
              {t('mini.toggle')}
              <ChevronDown className={cn('size-icon-sm transition-transform duration-150', picking && 'rotate-180')} aria-hidden strokeWidth={1.75} />
            </button>
            <div id="calendar-mini" className={cn(picking ? 'block' : 'hidden', 'rounded-xl border border-border-subtle bg-bg-surface p-3 lg:block lg:border-0 lg:bg-transparent lg:p-0')}>
              <MiniCalendar selected={anchor} today={today} onSelect={pickDay} />
            </div>
          </div>
          <div className="grid gap-2">
            <p className="text-xs font-medium uppercase tracking-wide text-fg-muted">{t('side.show')}</p>
            <FilterChips value={filter} onChange={setFilter} />
          </div>
          {onSubscribe ? (
            <Button variant="secondary" size="sm" className="justify-self-start" leading={<CalendarSync className="size-icon-sm" aria-hidden strokeWidth={1.75} />} onClick={onSubscribe}>{t('feed.subscribe')}</Button>
          ) : null}
          <p className="text-xs text-fg-muted">{t('zoneLabel', { zone: timezone, offset: zoneOffsetLabel(timezone, new Date(now), locale) })}</p>
        </aside>
        <div className="grid min-w-0 gap-6">
          <header className="flex flex-wrap items-center justify-between gap-4">
            <ViewToggle value={view} onChange={setView} />
            {isMonth ? null : (
              <div className="flex items-center gap-2">
                {picked && picked !== today ? <Button variant="secondary" size="sm" onClick={() => { setPicked(null); setPast(false); setMonth(monthOf(today)); }}>{t('month.today')}</Button> : null}
                {past ? null : <Button variant="ghost" size="sm" onClick={() => setPast(true)}>{t('pastLink')}</Button>}
              </div>
            )}
          </header>
      {isMonth && !(range.isError && !range.data) ? (
        // Siempre montada (con su propio esqueleto al cargar) para que cambiar de mes no pierda el foco ni el día elegido.
        <LazyMonthView month={month} onMonthChange={setMonth} today={today} selectedDay={picked} onDayChange={setPicked} timezone={timezone} events={monthEvents} deadlines={monthDeadlines}
          loading={range.isPending} now={now} showCourseName={showCourseName} meetingsEnabled={meetingsEnabled} onOpenEvent={detail.open} />
      ) : range.isPending ? (
        <div className="grid gap-5" role="status" aria-label={tc('loading')}><Skeleton className="h-24" /><Skeleton className="h-24" /><Skeleton className="h-24" /></div>
      ) : range.isError && !range.data ? (
        <Alert tone="danger" action={<Button variant="secondary" size="sm" onClick={() => void range.refetch()}>{t('retry')}</Button>}>{t('loadError')}</Alert>
      ) : days.length === 0 ? (
        <EmptyState title={t('empty')} description={t('emptyBody')} />
      ) : (
        days.map((day) => (
          <section key={day.key} aria-labelledby={`day-${day.key}`} className="grid gap-4">
            <h3 id={`day-${day.key}`} className="text-sm font-semibold text-fg-primary first-letter:uppercase"><time dateTime={day.key}>{day.heading}</time></h3>
            <ul className="grid gap-4">
              {day.list.map((entry) => (
                <li key={entry.kind === 'EVENT' ? `e-${entry.e.id}` : `d-${entry.d.kind}-${entry.d.itemId}`}>
                  {entry.kind === 'EVENT'
                    ? <EventCard event={entry.e} now={now} timezone={timezone} showCourseName={showCourseName} meetingsEnabled={meetingsEnabled} onOpen={detail.open} />
                    : <DeadlineCard deadline={entry.d} timezone={timezone} />}
                </li>
              ))}
            </ul>
          </section>
        ))
      )}
        </div>
      </div>
      {creating ? <LazyEventDialog courseId={courseId ?? null} defaultTimezone={timezone} meetingsEnabled={meetingsEnabled} onClose={() => setCreating(false)}
        onSaved={(saved) => { setCreating(false); detail.open(saved.id); }} /> : null}
      {detail.openId ? <EventDetailDialog id={detail.openId} timezone={timezone} now={now} showCourseName={showCourseName} meetingsEnabled={meetingsEnabled} onClose={detail.close} /> : null}
    </div>
  );
}
