'use client';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { Button, IconButton, Skeleton } from '@/components/ui';
import type { Deadline, EventView } from '@/lib/calendar/types';
import { cn } from '@/lib/utils/cn';
import { DeadlineCard, deadlineChipKey } from './deadline-card';
import { EventCard } from './event-card';
import { addDays, dayHeading, formatTime } from './format';
import { byDay, monthGrid, monthOf, moveFocus, shiftMonth } from './month';

/** Entradas que caben en una celda; el resto se resume en «+N más». */
const MAX_ENTRIES = 3;
/** Lunes cualquiera: de aquí salen los nombres de los días de la semana. */
const A_MONDAY = '2026-11-02';

type Entry = { kind: 'EVENT'; at: string; e: EventView } | { kind: 'DEADLINE'; at: string; d: Deadline };
const entryKey = (entry: Entry) => (entry.kind === 'EVENT' ? `e-${entry.e.id}` : `d-${entry.d.kind}-${entry.d.itemId}`);

export interface MonthViewProps {
  /** Mes visible («2026-11»). */
  month: string;
  onMonthChange: (month: string) => void;
  /** Hoy («2026-11-03») en la zona del usuario. */
  today: string;
  timezone: string;
  events: EventView[];
  deadlines: Deadline[];
  loading: boolean;
  now: number;
  showCourseName: boolean;
  /** La institución ofrece reuniones en la plataforma (se pasa al diálogo de edición de cada evento). */
  meetingsEnabled?: boolean;
  onOpenEvent: (id: string) => void;
  /** Día elegido desde fuera (el minicalendario): la cuadrícula lo marca y lo muestra debajo. */
  selectedDay?: string | null;
  /** Avisa del día que se elige dentro de la cuadrícula, para que el minicalendario lo siga. */
  onDayChange?: (day: string) => void;
}

/** Día de calendario («2026-11-03») como instante al mediodía UTC, para dar formato al día sin que ninguna zona lo desplace. */
const noon = (day: string) => `${day}T12:00:00Z`;

const CELL_HEIGHT = 'h-14 sm:h-32';

/** Esqueleto con las mismas filas y alturas que la cuadrícula, para que cargar no la mueva. */
function GridSkeleton({ rows }: { rows: number }) {
  return (
    <div aria-hidden className="grid gap-px overflow-hidden rounded-xl border border-border-subtle bg-border-subtle">
      {Array.from({ length: rows }, (_, r) => (
        <div key={r} className="grid grid-cols-7 gap-px">
          {Array.from({ length: 7 }, (_, c) => <Skeleton key={c} className={cn('rounded-none', CELL_HEIGHT)} />)}
        </div>
      ))}
    </div>
  );
}

/**
 * Vista de mes de la pestaña «Calendario»: cuadrícula de lunes a domingo con hasta 3 entradas por día y «+N más», y debajo la lista del día
 * elegido. Los días se calculan en la zona del usuario. Es una rejilla accesible (`grid`) con foco itinerante: una sola celda en el orden de
 * tabulación y las flechas, Inicio/Fin y RePág/AvPág para moverse entre días. No pide datos: los recibe por props.
 */
export function MonthView({ month, onMonthChange, today, timezone, events, deadlines, loading, now, showCourseName, meetingsEnabled, onOpenEvent, selectedDay, onDayChange }: MonthViewProps) {
  const t = useTranslations('calendar.month');
  const tc = useTranslations('calendar');
  const locale = useLocale();
  const [selected, setSelectedState] = useState<string | null>(selectedDay ?? null);
  const [focus, setFocus] = useState<string>(selectedDay ?? today);
  const gridRef = useRef<HTMLDivElement>(null);
  const detailRef = useRef<HTMLElement>(null);
  const moveDomFocus = useRef(false);

  const setSelected = (next: string | null) => {
    setSelectedState(next);
    if (next) onDayChange?.(next);
  };
  // Un día elegido desde fuera (el minicalendario) se marca aquí sin devolverlo al padre.
  const [seenDay, setSeenDay] = useState(selectedDay);
  if (selectedDay !== seenDay) {
    setSeenDay(selectedDay);
    if (selectedDay) {
      setSelectedState(selectedDay);
      setFocus(selectedDay);
    }
  }

  // Un día elegido desde fuera lleva la vista hasta su lista (debajo de la cuadrícula), por si no cabe en pantalla.
  useEffect(() => {
    if (selectedDay) detailRef.current?.scrollIntoView?.({ block: 'nearest', behavior: 'smooth' });
  }, [selectedDay]);

  const weeks = useMemo(() => monthGrid(month, today), [month, today]);
  const entriesByDay = useMemo(() => {
    const entries: Entry[] = [
      ...events.map((e): Entry => ({ kind: 'EVENT', at: e.startsAt, e })),
      ...deadlines.map((d): Entry => ({ kind: 'DEADLINE', at: d.at, d })),
    ];
    return byDay(entries, (entry) => entry.at, timezone);
  }, [events, deadlines, timezone]);

  const title = useMemo(() => new Intl.DateTimeFormat(locale, { month: 'long', year: 'numeric', timeZone: 'UTC' }).format(new Date(noon(`${month}-01`))), [locale, month]);
  const weekdays = useMemo(() => {
    const short = new Intl.DateTimeFormat(locale, { weekday: 'short', timeZone: 'UTC' });
    const long = new Intl.DateTimeFormat(locale, { weekday: 'long', timeZone: 'UTC' });
    return Array.from({ length: 7 }, (_, i) => ({ short: short.format(new Date(noon(addDays(A_MONDAY, i)))), long: long.format(new Date(noon(addDays(A_MONDAY, i)))) }));
  }, [locale]);

  // El día con el foco itinerante tiene que estar en la cuadrícula visible (también un día atenuado de fuera del mes, si se hizo clic en él);
  // si no (otro mes), el de hoy o el día 1.
  const rovingDay = weeks.some((w) => w.some((c) => c.date === focus)) ? focus : monthOf(today) === month ? today : `${month}-01`;

  // Tras mover el foco con el teclado, el DOM lo sigue una vez pintada la celda (puede ser de otro mes).
  useEffect(() => {
    // Si el padre aún no ha pintado el mes nuevo, la petición espera a que llegue.
    if (!moveDomFocus.current || monthOf(focus) !== month) return;
    const el = gridRef.current?.querySelector<HTMLElement>(`[data-day="${focus}"]`);
    if (!el) return;
    moveDomFocus.current = false;
    el.focus();
  }, [focus, month, loading]);

  function changeMonth(next: string) {
    setSelectedState(null);
    onMonthChange(next);
  }

  function goToToday() {
    setSelected(today);
    setFocus(today);
    if (monthOf(today) !== month) onMonthChange(monthOf(today));
  }

  function onCellKeyDown(day: string, e: KeyboardEvent<HTMLDivElement>) {
    // Las teclas de un botón de dentro de la celda (entrada, «+N más») son suyas.
    if (e.target !== e.currentTarget) return;
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      setSelected(day);
      return;
    }
    const next = moveFocus(day, e.key);
    if (!next) return;
    e.preventDefault();
    moveDomFocus.current = true;
    setFocus(next);
    if (monthOf(next) !== month) changeMonth(monthOf(next));
  }

  const selectedEntries = selected ? entriesByDay.get(selected) ?? [] : [];

  return (
    <div className="grid gap-6">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <h3 className="text-lg font-semibold text-fg-primary first-letter:uppercase">{title}</h3>
        <div className="flex items-center gap-2">
          <IconButton label={t('prev')} size="sm" onClick={() => changeMonth(shiftMonth(month, -1))}><ChevronLeft className="size-icon" aria-hidden strokeWidth={1.75} /></IconButton>
          <Button variant="secondary" size="sm" onClick={goToToday}>{t('today')}</Button>
          <IconButton label={t('next')} size="sm" onClick={() => changeMonth(shiftMonth(month, 1))}><ChevronRight className="size-icon" aria-hidden strokeWidth={1.75} /></IconButton>
        </div>
      </div>

      <div className="grid overflow-hidden rounded-xl border border-border-subtle bg-bg-surface" aria-busy={loading || undefined}>
        {loading ? (
          <>
            <div aria-hidden className="grid grid-cols-7 border-b border-border-subtle bg-fill-subtle">
              {weekdays.map((d) => <span key={d.long} className="px-1 py-3 text-center text-xs font-medium text-fg-muted first-letter:uppercase sm:px-3">{d.short}</span>)}
            </div>
            <GridSkeleton rows={weeks.length} />
          </>
        ) : (
          <div ref={gridRef} role="grid" aria-label={title}>
            <div role="row" className="grid grid-cols-7 border-b border-border-subtle bg-fill-subtle">
              {weekdays.map((d) => (
                <div key={d.long} role="columnheader" className="px-1 py-3 text-center text-xs font-medium text-fg-muted first-letter:uppercase sm:px-3">
                  <abbr title={d.long} className="no-underline">{d.short}</abbr>
                </div>
              ))}
            </div>
            {weeks.map((week) => (
              <div key={week[0]!.date} role="row" className="grid grid-cols-7">
                {week.map((c) => {
                  const entries = entriesByDay.get(c.date) ?? [];
                  const shown = entries.slice(0, MAX_ENTRIES);
                  const hidden = entries.length - shown.length;
                  const isSelected = selected === c.date;
                  return (
                    <div key={c.date} role="gridcell" data-day={c.date} tabIndex={c.date === rovingDay ? 0 : -1} aria-selected={isSelected}
                      aria-current={c.isToday ? 'date' : undefined}
                      aria-label={`${dayHeading(noon(c.date), locale, 'UTC')}, ${t('count', { n: entries.length })}`}
                      onClick={() => { setSelected(c.date); setFocus(c.date); }} onKeyDown={(e) => onCellKeyDown(c.date, e)}
                      className={cn('relative flex cursor-pointer flex-col gap-1 overflow-hidden border-b border-e border-border-subtle p-1 text-start transition-colors duration-150 hover:bg-fill-subtle focus-visible:focus-ring focus-visible:-outline-offset-2 sm:p-2',
                        CELL_HEIGHT, !c.inMonth && 'bg-fill-subtle/50 text-fg-muted', isSelected && 'bg-fill-subtle ring-2 ring-inset ring-fill-strong')}>
                      <span className={cn('inline-flex size-6 items-center justify-center self-start rounded-full text-xs font-medium tabular-nums', c.isToday ? 'bg-fill-strong text-fg-on-strong' : isSelected ? 'bg-fill-strong/10 font-semibold text-fg-primary' : c.inMonth ? 'text-fg-primary' : 'text-fg-muted')}>
                        {Number(c.date.slice(8))}
                      </span>
                      {/* Móvil: puntos en lugar de títulos; el nombre de la celda ya dice cuántos eventos hay. */}
                      <span aria-hidden className="flex gap-1 sm:hidden">
                        {shown.map((entry) => <span key={entryKey(entry)} className={cn('size-1.5 rounded-full', entry.kind === 'EVENT' ? 'bg-fill-strong' : 'bg-status-warning')} />)}
                      </span>
                      <ul className="hidden min-w-0 gap-0.5 sm:grid">
                        {shown.map((entry) => (
                          <li key={entryKey(entry)} className="min-w-0">
                            {entry.kind === 'EVENT' ? (
                              <button type="button" tabIndex={c.date === rovingDay ? 0 : -1} onClick={(ev) => { ev.stopPropagation(); onOpenEvent(entry.e.id); }}
                                className="flex w-full min-w-0 gap-1 rounded-sm bg-fill-subtle px-1 py-0.5 text-start text-xs text-fg-primary hover:underline focus-visible:focus-ring">
                                <span className="shrink-0 tabular-nums text-fg-muted">{formatTime(entry.e.startsAt, locale, timezone)}</span>
                                {' '}
                                <span className="min-w-0 truncate">{entry.e.title}</span>
                              </button>
                            ) : (
                              <span className="flex min-w-0 gap-1 rounded-sm border-s-2 border-status-warning px-1 py-0.5 text-xs text-fg-primary">
                                <span className="shrink-0 font-medium text-status-warning">{tc(deadlineChipKey(entry.d.kind))}</span>
                                {' '}
                                <span className="min-w-0 truncate">{entry.d.title}</span>
                              </span>
                            )}
                          </li>
                        ))}
                      </ul>
                      {hidden > 0 ? (
                        <button type="button" tabIndex={c.date === rovingDay ? 0 : -1} onClick={(ev) => { ev.stopPropagation(); setSelected(c.date); setFocus(c.date); }}
                          className="hidden self-start rounded-sm px-1 text-xs font-medium text-fg-muted hover:text-fg-primary hover:underline focus-visible:focus-ring sm:block">
                          {t('more', { n: hidden })}
                        </button>
                      ) : null}
                    </div>
                  );
                })}
              </div>
            ))}
          </div>
        )}
      </div>

      {selected && !loading ? (
        <section ref={detailRef} aria-labelledby="month-day-heading" className="grid scroll-mt-9 gap-4">
          <h3 id="month-day-heading" className="text-sm font-semibold text-fg-primary first-letter:uppercase"><time dateTime={selected}>{dayHeading(noon(selected), locale, 'UTC')}</time></h3>
          {selectedEntries.length === 0 ? (
            <p className="text-sm text-fg-muted">{t('emptyDay')}</p>
          ) : (
            <ul className="grid gap-4">
              {selectedEntries.map((entry) => (
                <li key={entryKey(entry)}>
                  {entry.kind === 'EVENT'
                    ? <EventCard event={entry.e} now={now} timezone={timezone} showCourseName={showCourseName} meetingsEnabled={meetingsEnabled} onOpen={onOpenEvent} />
                    : <DeadlineCard deadline={entry.d} timezone={timezone} />}
                </li>
              ))}
            </ul>
          )}
        </section>
      ) : null}
    </div>
  );
}
