/** Tamaño de trozo de la caché del borde: cada trozo es una entrada propia (`/_c/<key>/<n>`) y un `Range` solo trae los que toca. */
export const CHUNK_BYTES = 8 * 1024 * 1024;

export type RangeResult = { kind: 'full' } | { kind: 'partial'; start: number; end: number } | { kind: 'unsatisfiable' };

export interface ChunkSlice { index: number; offset: number; length: number; sliceStart: number; sliceEnd: number }

/**
 * Un solo rango `bytes=a-b`, `bytes=a-` o `bytes=-n`, recortado al tamaño (RFC 9110 §14.1.2). Varios rangos o una forma
 * desconocida se ignoran (respuesta completa, permitido por la RFC); un rango imposible es `unsatisfiable` (416).
 */
export function parseRange(header: string | null, size: number): RangeResult {
  if (header === null) return { kind: 'full' };
  const m = /^bytes=(\d*)-(\d*)$/.exec(header.trim());
  if (!m) return { kind: 'full' };
  const [, first, last] = m;
  if (first === '' && last === '') return { kind: 'full' };
  if (size <= 0) return { kind: 'unsatisfiable' };
  if (first === '') {
    const suffix = Number(last);
    if (suffix === 0) return { kind: 'unsatisfiable' };
    return { kind: 'partial', start: Math.max(0, size - suffix), end: size - 1 };
  }
  const start = Number(first);
  if (start >= size) return { kind: 'unsatisfiable' };
  const end = last === '' ? size - 1 : Math.min(Number(last), size - 1);
  if (end < start) return { kind: 'unsatisfiable' };
  return { kind: 'partial', start, end };
}

/** Trozos que cubren `start..end` (inclusive) de un objeto de `size` bytes, con la porción de cada uno que hay que entregar. */
export function chunkPlan(start: number, end: number, size: number): ChunkSlice[] {
  const plan: ChunkSlice[] = [];
  for (let index = Math.floor(start / CHUNK_BYTES); index <= Math.floor(end / CHUNK_BYTES); index++) {
    const offset = index * CHUNK_BYTES;
    const length = Math.min(CHUNK_BYTES, size - offset);
    plan.push({ index, offset, length, sliceStart: Math.max(start, offset) - offset, sliceEnd: Math.min(end, offset + length - 1) - offset + 1 });
  }
  return plan;
}
