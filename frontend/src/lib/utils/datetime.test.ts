import { relativeTime } from './datetime';

describe('relativeTime', () => {
  const ago = (ms: number) => new Date(Date.now() - ms).toISOString();
  it('says "ahora" under a minute', () => { expect(relativeTime(ago(5_000), 'es')).toBe('ahora'); });
  it('uses minutes, hours and days', () => {
    expect(relativeTime(ago(5 * 60_000), 'es')).toBe('hace 5 minutos');
    expect(relativeTime(ago(3 * 3_600_000), 'es')).toBe('hace 3 horas');
    expect(relativeTime(ago(2 * 86_400_000), 'en')).toBe('2 days ago');
  });
});
