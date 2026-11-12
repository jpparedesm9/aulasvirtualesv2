import { formatDay } from './dates';

describe('formatDay', () => {
  it('formatea el día tal cual, sin mover la zona', () => {
    expect(formatDay('2026-11-30', 'es', 'long')).toBe('30 de noviembre de 2026');
    expect(formatDay('2026-11-30', 'es')).toBe('30 nov 2026');
    expect(formatDay('2026-01-01', 'en', 'long')).toBe('January 1, 2026');
  });
});
