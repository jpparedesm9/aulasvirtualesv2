/**
 * File: gradebook/format.ts
 *
 * Formato y lectura de notas, puntos y porcentajes del libro de calificaciones. Los decimales se manejan en centésimas enteras para sumar
 * sin errores de coma flotante.
 */

/**
 * Constant: NO_GRADE
 *
 * «Sin nota»: nunca se muestra como 0.
 */
export const NO_GRADE = '—';

/**
 * Type: ParsedPoints
 *
 * Resultado de <parsePoints>.
 */
export type ParsedPoints = { kind: 'empty' } | { kind: 'value'; value: number } | { kind: 'error'; reason: 'not_a_number' | 'too_many_decimals' | 'negative' | 'above_max' };

/**
 * Function: formatPoints
 *
 * Puntos o una nota en la escala del curso: 2 decimales con el separador del idioma, sin separador de miles (como el CSV); <NO_GRADE> si no hay valor.
 */
export function formatPoints(value: number | null | undefined, locale: string): string {
  if (value === null || value === undefined) return NO_GRADE;
  return new Intl.NumberFormat(locale, { minimumFractionDigits: 2, maximumFractionDigits: 2, useGrouping: false }).format(value);
}

/**
 * Function: formatPercent
 *
 * Un porcentaje (33.33 → «33,33 %» en español).
 */
export function formatPercent(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 2 }).format(value / 100);
}

/**
 * Type: ParsedDecimal
 *
 * Resultado de <parseDecimal>: vacío, un valor en centésimas o el motivo del error.
 */
export type ParsedDecimal = { kind: 'empty' } | { kind: 'value'; cents: number } | { kind: 'error'; reason: 'not_a_number' | 'too_many_decimals' | 'out_of_range' };

/**
 * Function: parseDecimal
 *
 * Un decimal de 2 cifras escrito por el docente (porcentaje, máximo de puntos, nota mínima): acepta «33,33» y «33.33». Devuelve centésimas
 * enteras para sumar sin errores de coma flotante (33,33 + 33,33 + 33,34 = 100,00 exactos). `min`/`max` incluidos, en unidades.
 *
 * Parameters:
 *
 *    raw  - Texto escrito.
 *    opts - `min` y `max` en unidades; con `minExclusive` el mínimo no vale.
 */
export function parseDecimal(raw: string, { min, max, minExclusive = false }: { min: number; max: number; minExclusive?: boolean }): ParsedDecimal {
  const text = raw.trim();
  if (text === '') return { kind: 'empty' };
  if (!/^\d+(?:[.,]\d+)?$/.test(text)) return { kind: 'error', reason: /^-/.test(text) ? 'out_of_range' : 'not_a_number' };
  const [whole = '0', decimals = ''] = text.split(/[.,]/);
  const kept = decimals.replace(/0+$/, '');
  if (kept.length > 2) return { kind: 'error', reason: 'too_many_decimals' };
  const cents = Number(whole) * 100 + Number(kept.padEnd(2, '0') || '0');
  if (cents < min * 100 || (minExclusive && cents === min * 100) || cents > max * 100) return { kind: 'error', reason: 'out_of_range' };
  return { kind: 'value', cents };
}

/**
 * Function: formatDecimal
 *
 * Un decimal para editarlo: el separador del idioma, sin ceros de relleno («40», «33,33», «12,5»).
 */
export function formatDecimal(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, { maximumFractionDigits: 2, useGrouping: false }).format(value);
}

const NUMBER = /^-?\d+(?:[.,]\d+)?$/;

/**
 * Function: parsePoints
 *
 * Lo que escribe el docente en una celda manual: acepta «8,5» y «8.5»; vacío borra la nota. Las mismas reglas que el servidor (2
 * decimales, 0..máximo), que sigue siendo quien decide (su 422 se muestra igual).
 */
export function parsePoints(raw: string, max: number | null): ParsedPoints {
  const text = raw.trim();
  if (text === '') return { kind: 'empty' };
  if (!NUMBER.test(text)) return { kind: 'error', reason: 'not_a_number' };
  const [, decimals = ''] = text.split(/[.,]/);
  if (decimals.replace(/0+$/, '').length > 2) return { kind: 'error', reason: 'too_many_decimals' };
  const value = Number(text.replace(',', '.'));
  if (value < 0) return { kind: 'error', reason: 'negative' };
  if (max !== null && value > max) return { kind: 'error', reason: 'above_max' };
  return { kind: 'value', value };
}
