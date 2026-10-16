import { byDay, gridRange, monthGrid, monthOf, moveFocus, shiftMonth } from './month';

describe('month grid', () => {
  it('starts on the Monday before a month that starts on Sunday', () => {
    const g = monthGrid('2026-11', '2026-11-03');
    expect(g[0]![0]).toEqual({ date: '2026-10-26', inMonth: false, isToday: false });
    expect(g.flat().find((d) => d.date === '2026-11-01')).toMatchObject({ inMonth: true });
    expect(g.flat().find((d) => d.isToday)?.date).toBe('2026-11-03');
    expect(g.at(-1)!.at(-1)!.date).toBe('2026-12-06');
    expect(g).toHaveLength(6);
  });

  it('a February that starts on Monday with 28 days is exactly 4 weeks', () => {
    const g = monthGrid('2027-02', '2027-02-10');
    expect(g).toHaveLength(4);
    expect(g[0]![0]!.date).toBe('2027-02-01');
    expect(g[3]![6]!.date).toBe('2027-02-28');
    expect(g.flat().every((d) => d.inMonth)).toBe(true);
  });

  it('shifts months across years', () => {
    expect(shiftMonth('2026-12', 1)).toBe('2027-01');
    expect(shiftMonth('2027-01', -1)).toBe('2026-12');
    expect(monthOf('2026-11-30')).toBe('2026-11');
  });

  it('asks for the grid range in the user zone, also across a DST change', () => {
    expect(gridRange('2026-11', 'America/Guayaquil')).toEqual({ from: '2026-10-26T05:00:00.000Z', to: '2026-12-07T05:00:00.000Z' });
    // marzo de 2027 en Madrid: empieza el lunes 1 (UTC+1) y acaba el domingo 4 de abril (UTC+2)
    expect(gridRange('2027-03', 'Europe/Madrid')).toEqual({ from: '2027-02-28T23:00:00.000Z', to: '2027-04-04T22:00:00.000Z' });
  });

  it('groups by the local day of the zone, not the browser', () => {
    const items = [{ at: '2026-11-02T15:30:00Z' }, { at: '2026-11-02T14:00:00Z' }, { at: '2026-11-03T16:00:00Z' }];
    // 15:30Z = 00:30 del 3 en Tokio
    const g = byDay(items, (i) => i.at, 'Asia/Tokyo');
    expect([...g.keys()]).toEqual(['2026-11-02', '2026-11-03', '2026-11-04']);
    expect(g.get('2026-11-03')!.map((i) => i.at)).toEqual(['2026-11-02T15:30:00Z']);
  });

  it('moves the focus with the keyboard', () => {
    expect(moveFocus('2026-11-03', 'ArrowRight')).toBe('2026-11-04');
    expect(moveFocus('2026-11-03', 'ArrowUp')).toBe('2026-10-27');
    expect(moveFocus('2026-11-04', 'Home')).toBe('2026-11-02');
    expect(moveFocus('2026-11-04', 'End')).toBe('2026-11-08');
    expect(moveFocus('2027-03-31', 'PageUp')).toBe('2027-02-28');
    expect(moveFocus('2027-01-31', 'PageDown')).toBe('2027-02-28');
    expect(moveFocus('2026-11-03', 'a')).toBeNull();
  });
});
