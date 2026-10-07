import es from '../../../messages/es.json';
import en from '../../../messages/en.json';

const flatten = (o: Record<string, unknown>, prefix = ''): string[] =>
  Object.entries(o).flatMap(([k, v]) => (v && typeof v === 'object' ? flatten(v as Record<string, unknown>, `${prefix}${k}.`) : [`${prefix}${k}`]));

describe('messages', () => {
  it('es and en have exactly the same keys', () => {
    expect(flatten(en).sort()).toEqual(flatten(es).sort());
  });
  it('contain no forbidden marketing phrases', () => {
    const all = (JSON.stringify(es) + JSON.stringify(en)).toLowerCase();
    for (const bad of ['empoder', 'desbloque', 'clase mundial', 'viaje de aprendizaje', 'empower', 'unlock', 'world-class', 'learning journey']) {
      expect(all).not.toContain(bad);
    }
  });
});
