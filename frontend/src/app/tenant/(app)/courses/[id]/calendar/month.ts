import { addDays, dayKey, startOfDay } from './format';

export interface DayCell {
  date: string;
  inMonth: boolean;
  isToday: boolean;
}

/** Día de la semana con el lunes en 0 y el domingo en 6, para una fecha de calendario («2026-11-01» → 6). */
function weekday(day: string): number {
  const [y, m, d] = day.split('-').map(Number) as [number, number, number];
  return (new Date(Date.UTC(y, m - 1, d)).getUTCDay() + 6) % 7;
}

/** Mes («2026-11») del día dado. */
export const monthOf = (day: string) => day.slice(0, 7);

/** Mes desplazado n meses («2026-11», -1 → «2026-10»), sin zonas. */
export function shiftMonth(month: string, n: number): string {
  const [y, m] = month.split('-').map(Number) as [number, number];
  return new Date(Date.UTC(y, m - 1 + n, 1)).toISOString().slice(0, 7);
}

/** Primer y último día de la cuadrícula: del lunes de la semana del día 1 al domingo de la semana del último día. */
function gridBounds(month: string): { first: string; last: string } {
  const monthFirst = `${month}-01`;
  const monthLast = addDays(`${shiftMonth(month, 1)}-01`, -1);
  return { first: addDays(monthFirst, -weekday(monthFirst)), last: addDays(monthLast, 6 - weekday(monthLast)) };
}

/** Semanas (lunes a domingo) que cubren el mes; 4, 5 o 6 filas según haga falta. */
export function monthGrid(month: string, today: string): DayCell[][] {
  const { first, last } = gridBounds(month);
  const weeks: DayCell[][] = [];
  for (let start = first; start <= last; start = addDays(start, 7)) {
    weeks.push(Array.from({ length: 7 }, (_, i) => {
      const date = addDays(start, i);
      return { date, inMonth: monthOf(date) === month, isToday: date === today };
    }));
  }
  return weeks;
}

/** [from, to) en instantes ISO: 00:00 del primer día de la cuadrícula y 00:00 del día siguiente al último, en la zona dada. */
export function gridRange(month: string, zone: string): { from: string; to: string } {
  const { first, last } = gridBounds(month);
  return { from: startOfDay(first, zone), to: startOfDay(addDays(last, 1), zone) };
}

/** Agrupa por día local (en la zona dada, no la del navegador) y ordena por instante. */
export function byDay<T>(items: T[], at: (t: T) => string, zone: string): Map<string, T[]> {
  const out = new Map<string, T[]>();
  const sorted = [...items].sort((a, b) => Date.parse(at(a)) - Date.parse(at(b)));
  for (const item of sorted) {
    const key = dayKey(at(item), zone);
    const list = out.get(key);
    if (list) list.push(item);
    else out.set(key, [item]);
  }
  return out;
}

/** Mismo día del mes desplazado n meses; si no existe (31 → febrero), el último día de ese mes. */
function shiftMonthKeepingDay(day: string, n: number): string {
  const month = shiftMonth(monthOf(day), n);
  const lastDay = Number(addDays(`${shiftMonth(month, 1)}-01`, -1).slice(8));
  return `${month}-${String(Math.min(Number(day.slice(8)), lastDay)).padStart(2, '0')}`;
}

/** Día al que se mueve el foco con una tecla de la cuadrícula; null si la tecla no mueve. */
export function moveFocus(day: string, key: string): string | null {
  switch (key) {
    case 'ArrowLeft': return addDays(day, -1);
    case 'ArrowRight': return addDays(day, 1);
    case 'ArrowUp': return addDays(day, -7);
    case 'ArrowDown': return addDays(day, 7);
    case 'Home': return addDays(day, -weekday(day));
    case 'End': return addDays(day, 6 - weekday(day));
    case 'PageUp': return shiftMonthKeepingDay(day, -1);
    case 'PageDown': return shiftMonthKeepingDay(day, 1);
    default: return null;
  }
}
