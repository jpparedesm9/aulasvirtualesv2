import { isoToZonedLocal, zoneOffsetLabel, zonedLocalToIso } from './zoned';

describe('zonedLocalToIso', () => {
  it('converts a wall-clock time in a zone to the UTC instant', () => {
    expect(zonedLocalToIso('2026-11-03T10:00', 'America/Guayaquil')).toBe('2026-11-03T15:00:00.000Z');
  });
  it('handles zones around a DST change', () => {
    expect(zonedLocalToIso('2026-11-01T10:00', 'America/Mexico_City')).toBe('2026-11-01T16:00:00.000Z');
    expect(zonedLocalToIso('2026-10-25T02:30', 'Europe/Madrid')).toBe('2026-10-25T01:30:00.000Z');
    expect(zonedLocalToIso('2026-07-01T10:00', 'Europe/Madrid')).toBe('2026-07-01T08:00:00.000Z');
  });
  it('returns null for an invalid input', () => {
    expect(zonedLocalToIso('', 'UTC')).toBeNull();
    expect(zonedLocalToIso('2026-13-40T10:00', 'UTC')).toBeNull();
  });
  it('round-trips with isoToZonedLocal', () => {
    expect(isoToZonedLocal('2026-11-03T15:00:00Z', 'America/Guayaquil')).toBe('2026-11-03T10:00');
    expect(zonedLocalToIso(isoToZonedLocal('2026-07-01T08:00:00Z', 'Europe/Madrid'), 'Europe/Madrid')).toBe('2026-07-01T08:00:00.000Z');
  });
  it('labels the offset', () => {
    expect(zoneOffsetLabel('America/Guayaquil', new Date('2026-11-03T15:00:00Z'), 'es')).toMatch(/GMT-5|UTC-5|GMT−5/);
  });
});
