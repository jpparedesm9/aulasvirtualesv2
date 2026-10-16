import { countOccurrences, followStartDate, recurrenceDraftFrom, recurrenceSummary, remainingCount, sameRecurrence, seriesFromHere, validateRecurrence, weekdayOf } from './recurrence';
import type { EventSeries } from './types';

const weekly: EventSeries = { id: 's', freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], until: null, count: 6, startDate: '2026-11-03' };

const t = (key: string, v?: Record<string, string | number>) => `${key}${v ? JSON.stringify(v) : ''}`;

describe('recurrence', () => {
  it('knows the weekday of a wall date regardless of the browser zone', () => {
    expect(weekdayOf('2026-11-03')).toBe('TU');
    expect(weekdayOf('2027-01-31')).toBe('SU');
  });

  it('starts as "does not repeat" with the start day, 10 times, ending in three months', () => {
    expect(recurrenceDraftFrom(null, '2026-11-03')).toEqual({ kind: 'NONE', interval: 1, weekdays: ['TU'], endKind: 'COUNT', count: 10, until: '2027-02-03' });
  });

  it('loads an existing series', () => {
    const d = recurrenceDraftFrom({ id: 's', freq: 'WEEKLY', interval: 2, weekdays: ['TU', 'TH'], until: '2027-03-31', count: null, startDate: '2026-11-03' }, '2026-11-03');
    expect(d).toMatchObject({ kind: 'WEEKLY', interval: 2, weekdays: ['TU', 'TH'], endKind: 'UNTIL', until: '2027-03-31' });
  });

  it('counts occurrences like the backend generator', () => {
    expect(countOccurrences({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], until: '2026-11-19' }, '2026-11-03')).toBe(6);
    expect(countOccurrences({ freq: 'MONTHLY', interval: 1, until: '2027-07-31' }, '2027-01-31')).toBe(4);
    expect(countOccurrences({ freq: 'DAILY', interval: 2, until: '2027-01-08' }, '2027-01-04')).toBe(3);
  });

  it('validates like the backend', () => {
    const base = recurrenceDraftFrom(null, '2026-11-03');
    expect(validateRecurrence(base, '2026-11-03')).toEqual({ error: null, value: null });
    expect(validateRecurrence({ ...base, kind: 'WEEKLY' }, '2026-11-03').value).toEqual({ freq: 'WEEKLY', interval: 1, weekdays: ['TU'], count: 10 });
    expect(validateRecurrence({ ...base, kind: 'DAILY', count: 0 }, '2026-11-03').error).toBe('recurrence.invalidCount');
    expect(validateRecurrence({ ...base, kind: 'DAILY', count: 101 }, '2026-11-03').error).toBe('recurrence.invalidCount');
    expect(validateRecurrence({ ...base, kind: 'DAILY', endKind: 'UNTIL', until: '2026-11-02' }, '2026-11-03').error).toBe('recurrence.invalidUntil');
    expect(validateRecurrence({ ...base, kind: 'WEEKLY', endKind: 'UNTIL', until: '2027-11-05' }, '2026-11-03').error).toBe('recurrence.untilTooFar');
    expect(validateRecurrence({ ...base, kind: 'DAILY', endKind: 'UNTIL', until: '2027-05-20' }, '2026-11-03').error).toBe('recurrence.tooMany');
    expect(validateRecurrence({ ...base, kind: 'WEEKLY', weekdays: [] }, '2026-11-03').value?.weekdays).toEqual(['TU']);
    expect(validateRecurrence({ ...base, kind: 'WEEKLY', weekdays: ['TH'] }, '2026-11-03').value?.weekdays).toEqual(['TU', 'TH']);
    expect(validateRecurrence({ ...base, kind: 'MONTHLY' }, '2026-11-03').value).toEqual({ freq: 'MONTHLY', interval: 1, count: 10 });
  });

  it('rejects a count whose last occurrence falls past 366 days', () => {
    const base = recurrenceDraftFrom(null, '2027-01-15');
    expect(validateRecurrence({ ...base, kind: 'MONTHLY', count: 24 }, '2027-01-15').error).toBe('recurrence.untilTooFar');
  });

  it('compares a draft with the stored series', () => {
    const s = weekly;
    expect(sameRecurrence({ freq: 'WEEKLY', interval: 1, weekdays: ['TH', 'TU'], count: 6 }, s)).toBe(true);
    expect(sameRecurrence({ freq: 'WEEKLY', interval: 1, weekdays: ['TU'], count: 6 }, s)).toBe(false);
    expect(sameRecurrence(null, s)).toBe(false);
  });

  it('counts the occurrences left from one of them, as the backend does when regenerating', () => {
    // 3, 5, 10, 12, 17 y 19 de noviembre: desde el 10 quedan 4 (incluido el 10).
    expect(remainingCount(weekly, '2026-11-03')).toBe(6);
    expect(remainingCount(weekly, '2026-11-10')).toBe(4);
    expect(remainingCount(weekly, '2026-11-19')).toBe(1);
    expect(remainingCount(weekly, '2026-12-31')).toBe(1);
    // Una desprendida movida al viernes 6: antes de ella hay dos huecos (3 y 5).
    expect(remainingCount(weekly, '2026-11-06')).toBe(4);
    expect(remainingCount({ ...weekly, count: null, until: '2026-11-30' }, '2026-11-10')).toBeNull();
    expect(remainingCount({ ...weekly, freq: 'MONTHLY', weekdays: [], count: 4, startDate: '2027-01-31' }, '2027-05-31')).toBe(2);
  });

  it('describes the series as seen from an occurrence: its start day counts and the count is what is left', () => {
    expect(seriesFromHere(weekly, '2026-11-10', '2026-11-10')).toMatchObject({ weekdays: ['TU', 'TH'], count: 4 });
    expect(seriesFromHere(weekly, '2026-11-06', '2026-11-06')).toMatchObject({ weekdays: ['TU', 'TH', 'FR'], count: 4 });
    expect(seriesFromHere({ ...weekly, count: null, until: '2026-11-30' }, '2026-11-10', '2026-11-10')).toMatchObject({ count: null, until: '2026-11-30' });
  });

  it('follows a new start date: the old start weekday is replaced and, on creation, an until before it moves', () => {
    const d = { ...recurrenceDraftFrom(null, '2026-11-03'), kind: 'WEEKLY' as const, weekdays: ['TU' as const, 'TH' as const] };
    expect(followStartDate(d, '2026-11-03', '2026-11-04').weekdays).toEqual(['WE', 'TH']);
    expect(followStartDate(d, '2026-11-03', '2026-11-05').weekdays).toEqual(['TH']);
    // Si el día viejo no estaba elegido, los días no cambian.
    expect(followStartDate({ ...d, weekdays: ['TH'] }, '2026-11-03', '2026-11-04').weekdays).toEqual(['TH']);
    expect(followStartDate({ ...d, until: '2026-11-10' }, '2026-11-03', '2026-11-20').until).toBe('2027-02-20');
    expect(followStartDate({ ...d, until: '2026-12-10' }, '2026-11-03', '2026-11-20').until).toBe('2026-12-10');
    expect(followStartDate({ ...d, until: '2026-11-10' }, '2026-11-03', '2026-11-20', { keepUntil: true }).until).toBe('2026-11-10');
  });

  it('summarises the rule', () => {
    expect(recurrenceSummary({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], count: 12 }, '2026-11-03', t, 'es')).toContain('recurrence.summaryWeekly');
    expect(recurrenceSummary({ freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], count: 12 }, '2026-11-03', t, 'es')).toContain('martes y jueves');
    expect(recurrenceSummary({ freq: 'MONTHLY', interval: 1, count: 3 }, '2027-01-31', t, 'es')).toContain('"day":31');
  });
});
