import type { EventSeries, Freq, RecurrenceInput, Weekday } from './types';

/**
 * File: calendar/recurrence.ts
 *
 * Repetition rules for calendar events in the browser: form draft, validation with the same caps as the backend
 * (`OccurrenceGenerator`), occurrence counting and text summary. All calculation is on wall dates `yyyy-mm-dd` and does not depend
 * on the browser's time zone.
 */

/**
 * Type: RepeatKind
 *
 * Chosen repetition: none or a frequency.
 */
export type RepeatKind = 'NONE' | Freq;

/**
 * Interface: RecurrenceDraft
 *
 * What the form edits of the repetition; <validateRecurrence> turns it into the rule the API understands.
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
 * Days of the week in Monday-to-Sunday order.
 */
export const WEEKDAYS: readonly Weekday[] = ['MO', 'TU', 'WE', 'TH', 'FR', 'SA', 'SU'];

/**
 * Constants: MAX_OCCURRENCES, MAX_DAYS, MAX_INTERVAL
 *
 * Backend caps (OccurrenceGenerator): up to 100 occurrences, the last one no more than 366 days after the start, interval from 1 to 4.
 */
const MAX_OCCURRENCES = 100;
const MAX_DAYS = 366;
const MAX_INTERVAL = 4;
const DAY_MS = 86_400_000;

/**
 * Function: parseDay
 *
 * Wall date 'yyyy-mm-dd' as a number of days since 1970-01-01 in UTC; `null` if it is not a real date (e.g. February 31 does not
 * exist).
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
 * Day of the week of a wall date 'yyyy-mm-dd'.
 */
export function weekdayOf(localDate: string): Weekday {
  return WEEKDAYS[weekdayIndex(parseDay(localDate) ?? 0)] as Weekday;
}

/**
 * Function: threeMonthsLater
 *
 * The date three months after the start (the day is adjusted to the last of the month if it does not exist).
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
 * Form draft from the event's series (or without repetition): with no series, ten times and an end three months after the start.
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
 * Chosen days plus the start day (which always counts), in Monday-to-Sunday order.
 */
function withStartWeekday(weekdays: readonly Weekday[] | undefined, startLocalDate: string): Weekday[] {
  const set = new Set<Weekday>([...(weekdays ?? []), weekdayOf(startLocalDate)]);
  return WEEKDAYS.filter((w) => set.has(w));
}

/**
 * Function: candidates
 *
 * Candidate days in order, not past `last` (days since 1970): mirror of `OccurrenceGenerator.candidates`. In the monthly rule, a month without the start day (e.g. the 31st) is skipped.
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
 * With an end date, up to it; with a number of times, up to 10 years (like the backend), which `count` already bounds.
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
 * What remains of a series by number of times from one of its occurrences (included): `count` minus the rule's gaps from
 * `startDate` before `occurrenceLocalDate`, as the backend does when regenerating; minimum 1. The frontend does not know the excluded days,
 * so it does not subtract them (the backend does, because it counts gaps and not rows). `null` if the series ends on a date.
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
 * The series rule as the dialog sees it with «Todos» from an occurrence: with the draft's start day among its days and,
 * if it ends after N times, what remains from that occurrence. The draft is compared against it so as not to send a rule that was not touched.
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
 * The draft after changing the start date from `from` to `to`: if the old weekday was chosen, it is replaced by the new one
 * (the others stay); and, unless `keepUntil`, an end by date that falls before the new start moves to three months after it.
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
 * How many occurrences the rule gives from the start day (without excluded ones): mirror of the backend generator.
 */
export function countOccurrences(value: RecurrenceInput, startLocalDate: string): number {
  const start = parseDay(startLocalDate);
  return start === null ? 0 : occurrenceDays(value, start).length;
}

/**
 * Function: validateRecurrence
 *
 * Turns the draft into the API rule or into the error of the corresponding message key (`recurrence.invalidCount`,
 * `recurrence.invalidUntil`, `recurrence.untilTooFar` or `recurrence.tooMany`). Without repetition it returns both null. The interval is bounded
 * to 1..4 and in the weekly rule the start day is always included.
 *
 * Parameters:
 *
 *    d              - Form draft.
 *    startLocalDate - Start date of the event (`yyyy-mm-dd`).
 *
 * Returns:
 *
 *    `{ error, value }`: exactly one of the two is non-null, except without repetition (both null).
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
    // The last occurrence cannot go past 366 days after the start (otherwise the backend rejects the rule).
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
 * Is the draft's rule the one the series already has? (days only count in the weekly rule; absent ends are `null`).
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
 * «Cada 2 semanas el martes y el jueves, 12 veces»: the pieces go to the `recurrence.summary*` messages; the day names come from the locale.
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
