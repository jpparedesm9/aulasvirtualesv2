'use client';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { useLocale, useTranslations } from 'next-intl';
import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import { IconButton } from '@/components/ui';
import { cn } from '@/lib/utils/cn';
import { addDays, dayHeading } from './format';
import { monthGrid, monthOf, moveFocus, shiftMonth } from './month';

/** Lunes cualquiera: de aquí salen las iniciales de los días de la semana. */
const A_MONDAY = '2026-11-02';
/** Día de calendario como instante al mediodía UTC, para dar formato sin que ninguna zona lo desplace. */
const noon = (day: string) => `${day}T12:00:00Z`;

export interface MiniCalendarProps {
  /** Día elegido («2026-11-05»); la vista principal está en él. */
  selected: string;
  /** Hoy en la zona del usuario. */
  today: string;
  onSelect: (day: string) => void;
}

/**
 * Minicalendario lateral, como el de Google Calendar: un mes pequeño para saltar a cualquier día. El mes que enseña es suyo (se puede hojear
 * sin mover la vista principal) y sigue al día elegido cuando este cambia desde fuera. Cada día es un botón (`aria-pressed` el elegido,
 * `aria-current="date"` hoy) con foco itinerante: una sola tabulación y flechas, Inicio/Fin y RePág/AvPág para moverse. No pide datos.
 */
export function MiniCalendar({ selected, today, onSelect }: MiniCalendarProps) {
  const t = useTranslations('calendar.mini');
  const locale = useLocale();
  const [shown, setShown] = useState(() => monthOf(selected));
  const [focus, setFocus] = useState(selected);
  const ref = useRef<HTMLDivElement>(null);
  const moveDomFocus = useRef(false);

  // Si el día elegido cambia desde fuera (la vista de mes, «Hoy»), el minicalendario va a su mes.
  const [seen, setSeen] = useState(selected);
  if (selected !== seen) {
    setSeen(selected);
    setShown(monthOf(selected));
    setFocus(selected);
  }

  const weeks = useMemo(() => monthGrid(shown, today), [shown, today]);
  const title = useMemo(() => new Intl.DateTimeFormat(locale, { month: 'long', year: 'numeric', timeZone: 'UTC' }).format(new Date(noon(`${shown}-01`))), [locale, shown]);
  const weekdays = useMemo(() => {
    const narrow = new Intl.DateTimeFormat(locale, { weekday: 'narrow', timeZone: 'UTC' });
    const long = new Intl.DateTimeFormat(locale, { weekday: 'long', timeZone: 'UTC' });
    return Array.from({ length: 7 }, (_, i) => ({ narrow: narrow.format(new Date(noon(addDays(A_MONDAY, i)))), long: long.format(new Date(noon(addDays(A_MONDAY, i)))) }));
  }, [locale]);

  const roving = weeks.some((w) => w.some((c) => c.date === focus)) ? focus : monthOf(today) === shown ? today : `${shown}-01`;

  useEffect(() => {
    if (!moveDomFocus.current) return;
    const el = ref.current?.querySelector<HTMLElement>(`[data-mini-day="${focus}"]`);
    if (!el) return;
    moveDomFocus.current = false;
    el.focus();
  }, [focus, shown]);

  function onKeyDown(day: string, e: KeyboardEvent<HTMLButtonElement>) {
    const next = moveFocus(day, e.key);
    if (!next) return;
    e.preventDefault();
    moveDomFocus.current = true;
    setFocus(next);
    if (monthOf(next) !== shown) setShown(monthOf(next));
  }

  return (
    <div ref={ref} role="group" aria-label={t('label')} className="grid gap-2">
      <div className="flex items-center justify-between gap-2">
        <p aria-live="polite" className="text-sm font-semibold text-fg-primary first-letter:uppercase">{title}</p>
        <div className="flex items-center">
          <IconButton label={t('prev')} size="sm" onClick={() => setShown(shiftMonth(shown, -1))}><ChevronLeft className="size-icon" aria-hidden strokeWidth={1.75} /></IconButton>
          <IconButton label={t('next')} size="sm" onClick={() => setShown(shiftMonth(shown, 1))}><ChevronRight className="size-icon" aria-hidden strokeWidth={1.75} /></IconButton>
        </div>
      </div>
      <div className="grid grid-cols-7 text-center text-xs font-medium text-fg-muted" aria-hidden>
        {weekdays.map((d) => <span key={d.long} className="py-1 uppercase">{d.narrow}</span>)}
      </div>
      <div className="grid gap-y-0.5">
        {weeks.map((week) => (
          <div key={week[0]!.date} className="grid grid-cols-7 justify-items-center">
            {week.map((c) => {
              const isSelected = c.date === selected;
              return (
                <button key={c.date} type="button" data-mini-day={c.date} tabIndex={c.date === roving ? 0 : -1} aria-pressed={isSelected}
                  aria-current={c.isToday ? 'date' : undefined} aria-label={dayHeading(noon(c.date), locale, 'UTC')}
                  onClick={() => { setFocus(c.date); onSelect(c.date); }} onKeyDown={(e) => onKeyDown(c.date, e)}
                  className={cn('inline-flex size-8 items-center justify-center rounded-full text-xs tabular-nums transition-colors duration-150 focus-visible:focus-ring',
                    c.isToday ? 'bg-fill-strong font-semibold text-fg-on-strong' : isSelected ? 'bg-fill-subtle font-semibold text-fg-primary ring-1 ring-inset ring-fill-strong' : c.inMonth ? 'text-fg-primary hover:bg-fill-subtle' : 'text-fg-muted hover:bg-fill-subtle',
                    c.isToday && isSelected && 'ring-2 ring-offset-2 ring-fill-strong ring-offset-bg-surface')}>
                  {Number(c.date.slice(8))}
                </button>
              );
            })}
          </div>
        ))}
      </div>
    </div>
  );
}
