import { describe, expect, it } from 'vitest';
import { CHUNK_BYTES, chunkPlan, parseRange } from '../src/range';

describe('parseRange', () => {
  it('sin cabecera, vacía o con varios rangos → full', () => {
    expect(parseRange(null, 100)).toEqual({ kind: 'full' });
    expect(parseRange('', 100)).toEqual({ kind: 'full' });
    expect(parseRange('bytes=0-1,5-9', 100)).toEqual({ kind: 'full' });
    expect(parseRange('items=0-1', 100)).toEqual({ kind: 'full' });
  });
  it('rangos válidos, recortados al tamaño', () => {
    expect(parseRange('bytes=0-9', 100)).toEqual({ kind: 'partial', start: 0, end: 9 });
    expect(parseRange('bytes=10-', 100)).toEqual({ kind: 'partial', start: 10, end: 99 });
    expect(parseRange('bytes=-10', 100)).toEqual({ kind: 'partial', start: 90, end: 99 });
    expect(parseRange('bytes=0-999999999', 10)).toEqual({ kind: 'partial', start: 0, end: 9 });
    expect(parseRange('bytes=-500', 10)).toEqual({ kind: 'partial', start: 0, end: 9 });
  });
  it('no satisfacible', () => {
    expect(parseRange('bytes=100-', 100)).toEqual({ kind: 'unsatisfiable' });
    expect(parseRange('bytes=5-3', 100)).toEqual({ kind: 'unsatisfiable' });
    expect(parseRange('bytes=-0', 100)).toEqual({ kind: 'unsatisfiable' });
    expect(parseRange('bytes=0-', 0)).toEqual({ kind: 'unsatisfiable' });
  });
});

describe('chunkPlan', () => {
  const C = CHUNK_BYTES;
  it('un rango dentro del primer trozo', () => {
    expect(chunkPlan(10, 19, 3 * C)).toEqual([{ index: 0, offset: 0, length: C, sliceStart: 10, sliceEnd: 20 }]);
  });
  it('un rango que cruza trozos y termina en el último, recortado', () => {
    expect(chunkPlan(C - 1, 2 * C + 5, 2 * C + 100)).toEqual([
      { index: 0, offset: 0, length: C, sliceStart: C - 1, sliceEnd: C },
      { index: 1, offset: C, length: C, sliceStart: 0, sliceEnd: C },
      { index: 2, offset: 2 * C, length: 100, sliceStart: 0, sliceEnd: 6 },
    ]);
  });
});
