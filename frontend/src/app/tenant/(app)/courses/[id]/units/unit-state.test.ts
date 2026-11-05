import { createTranslator } from 'next-intl';
import es from '../../../../../../../messages/es.json';
import { deadline, event } from '../calendar/fixtures';
import { item, lockedSection, page, progress, section } from './fixtures';
import { unitContext, unitState } from './unit-state';

const t = createTranslator({ locale: 'es', messages: es, namespace: 'units' }) as unknown as (k: string, v?: Record<string, string | number>) => string;
// Lunes 2 de noviembre de 2026, 12:00Z.
const now = Date.parse('2026-11-02T12:00:00Z');
const opts = { now, timezone: 'America/Guayaquil', locale: 'es', t };
const s1 = section('s1', 'Números reales', 0, [item('a', 's1', 'RESOURCES'), item('b', 's1', 'RESOURCES'), item('c', 's1', 'ACTIVITIES'), item('d', 's1', 'ASSESSMENT')]);

describe('unitState', () => {
  it('done at 100 %', () => expect(unitState(s1, progress({ s1: 100 }))).toEqual({ state: 'done', percent: 100 }));
  it('inProgress at 60 %', () => expect(unitState(s1, progress({ s1: 60 }))).toEqual({ state: 'inProgress', percent: 60 }));
  it('available at 0 % with tracking (also when the unit is missing from the progress)', () => {
    expect(unitState(s1, progress({ s1: 0 }))).toEqual({ state: 'available', percent: 0 });
    expect(unitState(s1, progress({}))).toEqual({ state: 'available', percent: 0 });
  });
  it('untracked without tracking (teacher without enrolment, progress not loaded yet)', () => {
    expect(unitState(s1, progress({ s1: 50 }, false))).toEqual({ state: 'untracked', percent: null });
    expect(unitState(s1, undefined)).toEqual({ state: 'untracked', percent: null });
  });
  it('locked for a scheduled placeholder, even with tracking', () => {
    expect(unitState(lockedSection('s4', 'Sistemas', 3, '2026-11-24T15:00:00Z'), progress({ s4: 0 }))).toEqual({ state: 'locked', percent: null });
  });
});

describe('unitContext', () => {
  const classOfS1 = event({ id: 'e1', startsAt: '2026-11-05T15:00:00Z', endsAt: '2026-11-05T16:00:00Z', section: { id: 's1', title: 'Números reales', position: 0 } });
  const dueOfS1 = deadline({ itemId: 'c', at: '2026-11-06T04:59:00Z' });

  it('prefers the next class of the unit', () => {
    expect(unitContext(s1, page({ events: [classOfS1], deadlines: [dueOfS1] }), opts)).toMatch(/^Próxima clase: .*jue.*5.*10:00/);
  });

  it('ignores past classes and classes of other units', () => {
    const past = event({ id: 'e0', startsAt: '2026-11-01T15:00:00Z', endsAt: '2026-11-01T16:00:00Z', section: { id: 's1', title: 'x', position: 0 } });
    const other = event({ id: 'e2', startsAt: '2026-11-04T15:00:00Z', section: { id: 's2', title: 'x', position: 1 } });
    expect(unitContext(s1, page({ events: [past, other], deadlines: [dueOfS1] }), opts)).toBe('Próxima entrega: 5 nov');
  });

  it('a class in progress is still the next class (counts until it ends)', () => {
    const live = event({ id: 'e3', startsAt: '2026-11-02T11:30:00Z', endsAt: '2026-11-02T12:30:00Z', section: { id: 's1', title: 'x', position: 0 } });
    expect(unitContext(s1, page({ events: [classOfS1, live], deadlines: [dueOfS1] }), opts)).toMatch(/^Próxima clase: .*lun.*2.*06:30/);
  });

  it('then the next deadline of an item of the unit', () => {
    const foreign = deadline({ itemId: 'zz', at: '2026-11-03T04:59:00Z' });
    expect(unitContext(s1, page({ deadlines: [foreign, dueOfS1] }), opts)).toBe('Próxima entrega: 5 nov');
  });

  it('then the counts (resources vs the rest)', () => {
    expect(unitContext(s1, page(), opts)).toBe('2 recursos · 2 actividades');
    expect(unitContext(s1, undefined, opts)).toBe('2 recursos · 2 actividades');
  });

  it('null without items', () => {
    expect(unitContext(section('s9', 'Vacía', 0, []), page(), opts)).toBeNull();
  });
});
