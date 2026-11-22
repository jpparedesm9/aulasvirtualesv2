import type { EventSeries, Freq, RecurrenceInput, Weekday } from './types';

/**
 * File: calendar/recurrence.ts
 *
 * Reglas de repetición de los eventos del calendario en el navegador: borrador del formulario, validación con los mismos topes del backend
 * (`OccurrenceGenerator`), conteo de ocurrencias y resumen en texto. Todo el cálculo es sobre fechas de pared `yyyy-mm-dd` y no depende
 * de la zona del navegador.
 */

/**
 * Type: RepeatKind
 *
 * Repetición elegida: ninguna o una frecuencia.
 */
export type RepeatKind = 'NONE' | Freq;

/**
 * Interface: RecurrenceDraft
 *
 * Lo que el formulario edita de la repetición; <validateRecurrence> lo convierte en la regla que entiende la API.
 */
export interface RecurrenceDraft {
  kind: RepeatKind;
  interval: number;
  weekdays: Weekday[];
  endKind: 'COUNT' | 'UNTIL';
  count: number;
  /** 'yyyy-mm-dd' */
  until: string;
}

/**
 * Constant: WEEKDAYS
 *
 * Días de la semana en orden de lunes a domingo.
 */
export const WEEKDAYS: readonly Weekday[] = ['MO', 'TU', 'WE', 'TH', 'FR', 'SA', 'SU'];

/**
 * Constants: MAX_OCCURRENCES, MAX_DAYS, MAX_INTERVAL
 *
 * Topes del backend (OccurrenceGenerator): hasta 100 ocurrencias, la última a no más de 366 días del inicio, intervalo de 1 a 4.
 */
const MAX_OCCURRENCES = 100;
const MAX_DAYS = 366;
const MAX_INTERVAL = 4;
const DAY_MS = 86_400_000;

/**
 * Function: parseDay
 *
 * Fecha de pared 'yyyy-mm-dd' como número de días desde 1970-01-01 en UTC; `null` si no es una fecha real (no existe, p. ej., el 31 de
 * febrero).
 */
function parseDay(date: string): number | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(date);
  if (!m) return null;
  const ms = Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3]));
  const days = ms / DAY_MS;
  return fromDay(days) === date ? days : null;
}

function fromDay(days: number): string {
  return new Date(days * DAY_MS).toISOString().slice(0, 10);
}

function weekdayIndex(days: number): number {
  return (new Date(days * DAY_MS).getUTCDay() + 6) % 7;
}

function daysInMonth(year: number, month0: number): number {
  return new Date(Date.UTC(year, month0 + 1, 0)).getUTCDate();
}

/**
 * Function: weekdayOf
 *
 * Día de la semana de una fecha de pared 'yyyy-mm-dd'.
 */
export function weekdayOf(localDate: string): Weekday {
  return WEEKDAYS[weekdayIndex(parseDay(localDate) ?? 0)] as Weekday;
}

/**
 * Function: threeMonthsLater
 *
 * La fecha tres meses después del inicio (el día se ajusta al último del mes si no existe).
 */
function threeMonthsLater(startLocalDate: string): string {
  const d = new Date((parseDay(startLocalDate) ?? 0) * DAY_MS);
  const total = d.getUTCFullYear() * 12 + d.getUTCMonth() + 3;
  const year = Math.floor(total / 12);
  const month0 = total % 12;
  return fromDay(Date.UTC(year, month0, Math.min(d.getUTCDate(), daysInMonth(year, month0))) / DAY_MS);
}

/**
 * Function: recurrenceDraftFrom
 *
 * Borrador del formulario a partir de la serie del evento (o sin repetición): sin serie, diez veces y fin tres meses después del inicio.
 */
export function recurrenceDraftFrom(series: EventSeries | null, startLocalDate: string): RecurrenceDraft {
  const startDay = weekdayOf(startLocalDate);
  if (!series) return { kind: 'NONE', interval: 1, weekdays: [startDay], endKind: 'COUNT', count: 10, until: threeMonthsLater(startLocalDate) };
  return {
    kind: series.freq,
    interval: series.interval,
    weekdays: series.weekdays.length > 0 ? series.weekdays : [startDay],
    endKind: series.until ? 'UNTIL' : 'COUNT',
    count: series.count ?? 10,
    until: series.until ?? threeMonthsLater(startLocalDate),
  };
}

/**
 * Function: withStartWeekday
 *
 * Días elegidos más el día de inicio (que siempre cuenta), en orden de lunes a domingo.
 */
function withStartWeekday(weekdays: readonly Weekday[] | undefined, startLocalDate: string): Weekday[] {
  const set = new Set<Weekday>([...(weekdays ?? []), weekdayOf(startLocalDate)]);
  return WEEKDAYS.filter((w) => set.has(w));
}

/**
 * Function: candidates
 *
 * Días candidatos en orden, sin pasar de `last` (días desde 1970): espejo de `OccurrenceGenerator.candidates`. En la mensual, un mes sin el día de inicio (p. ej. el 31) se salta.
 */
function candidates(value: RecurrenceInput, start: number, last: number): number[] {
  const out: number[] = [];
  const step = value.interval;
  if (value.freq === 'DAILY') {
    for (let d = start; d <= last; d += step) out.push(d);
  } else if (value.freq === 'WEEKLY') {
    const offsets = withStartWeekday(value.weekdays, fromDay(start)).map((w) => WEEKDAYS.indexOf(w));
    for (let week = start - weekdayIndex(start); week <= last; week += step * 7) {
      for (const offset of offsets) {
        const d = week + offset;
        if (d >= start && d <= last) out.push(d);
      }
    }
  } else {
    const first = new Date(start * DAY_MS);
    const dom = first.getUTCDate();
    for (let months = first.getUTCFullYear() * 12 + first.getUTCMonth(); ; months += step) {
      const year = Math.floor(months / 12);
      const month0 = months % 12;
      if (Date.UTC(year, month0, 1) / DAY_MS > last) break;
      if (dom <= daysInMonth(year, month0)) {
        const d = Date.UTC(year, month0, dom) / DAY_MS;
        if (d <= last) out.push(d);
      }
    }
  }
  return out;
}

/**
 * Function: occurrenceDays
 *
 * Con fecha de fin, hasta ella; con número de veces, hasta 10 años (como el backend), que `count` ya acota.
 */
function occurrenceDays(value: RecurrenceInput, start: number): number[] {
  if (value.count !== undefined) {
    const d = new Date(start * DAY_MS);
    const last = Date.UTC(d.getUTCFullYear() + 10, d.getUTCMonth(), d.getUTCDate()) / DAY_MS;
    return candidates(value, start, last).slice(0, value.count);
  }
  const until = parseDay(value.until ?? '');
  return until === null ? [] : candidates(value, start, until);
}

/**
 * Function: remainingCount
 *
 * Las que quedan de una serie por número de veces desde una de sus ocurrencias (incluida): `count` menos los huecos de la regla desde
 * `startDate` anteriores a `occurrenceLocalDate`, como hace el backend al regenerar; mínimo 1. El frontend no conoce los días excluidos,
 * así que no los descuenta (el backend sí, porque cuenta los huecos y no las filas). `null` si la serie termina en una fecha.
 */
export function remainingCount(series: EventSeries, occurrenceLocalDate: string): number | null {
  if (series.count === null) return null;
  const start = parseDay(series.startDate);
  const day = parseDay(occurrenceLocalDate);
  if (start === null || day === null || day <= start) return series.count;
  const rule: RecurrenceInput = { freq: series.freq, interval: Math.max(1, series.interval), weekdays: series.weekdays, count: series.count };
  return Math.max(1, series.count - candidates(rule, start, day - 1).length);
}

/**
 * Function: seriesFromHere
 *
 * La regla de la serie tal como la ve el diálogo con «Todos» desde una ocurrencia: con el día de inicio del borrador entre sus días y,
 * si termina tras N veces, las que quedan desde esa ocurrencia. Con ella se compara el borrador para no enviar una regla que no se tocó.
 */
export function seriesFromHere(series: EventSeries, occurrenceLocalDate: string, startLocalDate: string): EventSeries {
  return {
    ...series,
    weekdays: series.freq === 'WEEKLY' ? withStartWeekday(series.weekdays, startLocalDate) : series.weekdays,
    count: remainingCount(series, occurrenceLocalDate),
  };
}

/**
 * Function: followStartDate
 *
 * El borrador tras cambiar la fecha de inicio de `from` a `to`: si el día de la semana viejo estaba elegido, se sustituye por el nuevo
 * (los demás se quedan); y, salvo `keepUntil`, un fin por fecha que quede antes del nuevo inicio pasa a tres meses después de él.
 */
export function followStartDate(d: RecurrenceDraft, from: string, to: string, { keepUntil = false }: { keepUntil?: boolean } = {}): RecurrenceDraft {
  if (parseDay(from) === null || parseDay(to) === null) return d;
  const old = weekdayOf(from);
  const weekdays = d.weekdays.includes(old) ? WEEKDAYS.filter((w) => w === weekdayOf(to) || (w !== old && d.weekdays.includes(w))) : d.weekdays;
  const until = !keepUntil && (parseDay(d.until) ?? Infinity) < (parseDay(to) as number) ? threeMonthsLater(to) : d.until;
  return { ...d, weekdays, until };
}

/**
 * Function: countOccurrences
 *
 * Cuántas ocurrencias da la regla desde el día de inicio (sin excluidos): espejo del generador del backend.
 */
export function countOccurrences(value: RecurrenceInput, startLocalDate: string): number {
  const start = parseDay(startLocalDate);
  return start === null ? 0 : occurrenceDays(value, start).length;
}

/**
 * Function: validateRecurrence
 *
 * Convierte el borrador en la regla de la API o en el error de la clave de mensaje correspondiente (`recurrence.invalidCount`,
 * `recurrence.invalidUntil`, `recurrence.untilTooFar` o `recurrence.tooMany`). Sin repetición devuelve ambos nulos. El intervalo se acota
 * a 1..4 y en la semanal siempre entra el día de inicio.
 *
 * Parameters:
 *
 *    d              - Borrador del formulario.
 *    startLocalDate - Fecha de inicio del evento (`yyyy-mm-dd`).
 *
 * Returns:
 *
 *    `{ error, value }`: exactamente uno de los dos es no nulo, salvo sin repetición (ambos nulos).
 */
export function validateRecurrence(d: RecurrenceDraft, startLocalDate: string): { error: string | null; value: RecurrenceInput | null } {
  const fail = (error: string) => ({ error, value: null });
  if (d.kind === 'NONE') return { error: null, value: null };
  const start = parseDay(startLocalDate);
  if (start === null) return fail('recurrence.invalidUntil');
  const interval = Math.min(Math.max(Math.trunc(Number(d.interval)) || 1, 1), MAX_INTERVAL);
  const base: RecurrenceInput = { freq: d.kind, interval };
  if (d.kind === 'WEEKLY') base.weekdays = withStartWeekday(d.weekdays, startLocalDate);

  if (d.endKind === 'COUNT') {
    if (!Number.isInteger(d.count) || d.count < 1 || d.count > MAX_OCCURRENCES) return fail('recurrence.invalidCount');
    const value: RecurrenceInput = { ...base, count: d.count };
    // La última ocurrencia no puede pasar de 366 días tras el inicio (si no, el backend rechaza la regla).
    if (candidates(value, start, start + MAX_DAYS).length < d.count) return fail('recurrence.untilTooFar');
    return { error: null, value };
  }

  const until = parseDay(d.until);
  if (until === null || until < start) return fail('recurrence.invalidUntil');
  if (until > start + MAX_DAYS) return fail('recurrence.untilTooFar');
  const value: RecurrenceInput = { ...base, until: d.until };
  if (occurrenceDays(value, start).length > MAX_OCCURRENCES) return fail('recurrence.tooMany');
  return { error: null, value };
}

/**
 * Function: sameRecurrence
 *
 * ¿La regla del borrador es la que ya tiene la serie? (los días solo cuentan en la semanal; los fines ausentes valen `null`).
 */
export function sameRecurrence(a: RecurrenceInput | null, b: EventSeries | null): boolean {
  if (a === null || b === null) return a === b;
  if (a.freq !== b.freq || a.interval !== b.interval) return false;
  if ((a.until ?? null) !== b.until || (a.count ?? null) !== b.count) return false;
  if (a.freq !== 'WEEKLY') return true;
  const left = new Set(a.weekdays ?? []);
  const right = new Set(b.weekdays);
  return left.size === right.size && [...left].every((w) => right.has(w));
}

type Translate = (key: string, values?: Record<string, string | number>) => string;

/**
 * Function: recurrenceSummary
 *
 * «Cada 2 semanas el martes y el jueves, 12 veces»: las piezas van a los mensajes `recurrence.summary*`; los días salen del idioma.
 */
export function recurrenceSummary(r: RecurrenceInput | EventSeries, startLocalDate: string, t: Translate, locale: string): string {
  const start = parseDay(startLocalDate) ?? 0;
  const weekday = new Intl.DateTimeFormat(locale, { weekday: 'long', timeZone: 'UTC' });
  const days = new Intl.ListFormat(locale, { type: 'conjunction' }).format(
    withStartWeekday(r.weekdays, startLocalDate).map((w) => weekday.format(new Date(Date.UTC(2024, 0, 1 + WEEKDAYS.indexOf(w))))),
  );
  const end = r.count != null
    ? t('recurrence.endCount', { n: r.count })
    : t('recurrence.endUntil', { date: new Intl.DateTimeFormat(locale, { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' }).format(new Date((parseDay(r.until ?? '') ?? start) * DAY_MS)) });
  const key = r.freq === 'DAILY' ? 'recurrence.summaryDaily' : r.freq === 'WEEKLY' ? 'recurrence.summaryWeekly' : 'recurrence.summaryMonthly';
  return t(key, { n: r.interval, days, day: new Date(start * DAY_MS).getUTCDate(), end });
}
