/** «Sin nota»: nunca se muestra como 0. */
export const NO_GRADE = '—';

export type ParsedPoints = { kind: 'empty' } | { kind: 'value'; value: number } | { kind: 'error'; reason: 'not_a_number' | 'too_many_decimals' | 'negative' | 'above_max' };

/** Puntos o una nota en la escala del curso: 2 decimales con el separador del idioma, sin separador de miles (como el CSV). */
export function formatPoints(value: number | null | undefined, locale: string): string {
  if (value === null || value === undefined) return NO_GRADE;
  return new Intl.NumberFormat(locale, { minimumFractionDigits: 2, maximumFractionDigits: 2, useGrouping: false }).format(value);
}

/** Un porcentaje (33.33 → «33,33 %» en español). */
export function formatPercent(value: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 2 }).format(value / 100);
}

const NUMBER = /^-?\d+(?:[.,]\d+)?$/;

/**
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
