import aulas from './fixtures/aulas.json';
import { themeTokensSchema } from './schema';
import { diffOverrides, getTokenAt, setTokenAt } from './editor';

const base = themeTokensSchema.parse(aulas);

describe('theme editor helpers', () => {
  it('diffOverrides returns only changed leaves', () => {
    const current = setTokenAt(base, 'color.accent.default', '#112233');
    expect(diffOverrides(base, current)).toEqual({ color: { accent: { default: '#112233' } } });
  });
  it('diffOverrides returns {} when equal', () => {
    expect(diffOverrides(base, structuredClone(base))).toEqual({});
  });
  it('setTokenAt handles numbers and enums; getTokenAt reads back', () => {
    expect(setTokenAt(base, 'radius.xl', 24).radius.xl).toBe(24);
    expect(setTokenAt(base, 'colorScheme', 'dark').colorScheme).toBe('dark');
    expect(getTokenAt(base, 'font.sans')).toBe('Geist');
  });
  it('setTokenAt does not mutate the input and diffOverrides handles scalars and several groups', () => {
    const snapshot = structuredClone(base);
    const next = setTokenAt(setTokenAt(setTokenAt(base, 'colorScheme', 'dark'), 'font.baseSizePx', 17), 'color.bg.app', '#000000');
    expect(base).toEqual(snapshot);
    expect(diffOverrides(base, next)).toEqual({ colorScheme: 'dark', font: { baseSizePx: 17 }, color: { bg: { app: '#000000' } } });
  });
  it('setTokenAt refuses prototype-polluting paths', () => {
    expect(() => setTokenAt(base, '__proto__.polluted', 1)).toThrow();
    expect(({} as Record<string, unknown>).polluted).toBeUndefined();
  });
});
