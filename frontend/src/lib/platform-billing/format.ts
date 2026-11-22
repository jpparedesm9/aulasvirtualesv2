import type { BillingSubscriptionStatus } from '@/lib/api/types';

/**
 * File: platform-billing/format.ts
 *
 * Conversión y lectura de importes, enteros y fechas de los formularios del portal de cobros de plataforma.
 */

/**
 * Constant: MAX_PRICE_USD
 *
 * Precio máximo que acepta el backend (`@Max(100_000_000)` céntimos).
 */
export const MAX_PRICE_USD = 1_000_000;

/**
 * Function: usdToCents
 *
 * Importe en USD escrito por la persona → céntimos. Acepta «25», «25.5», «25,50»; devuelve `null` si no es un importe válido
 * (negativo, más de dos decimales, texto o por encima de <MAX_PRICE_USD>).
 */
export function usdToCents(text: string): number | null {
  const s = text.trim().replace(',', '.');
  if (!/^\d{1,7}(\.\d{1,2})?$/.test(s)) return null;
  const cents = Math.round(Number(s) * 100);
  return cents <= MAX_PRICE_USD * 100 ? cents : null;
}

/**
 * Function: centsToUsd
 *
 * Céntimos → texto para el campo de importe («2500» → «25.00»).
 */
export function centsToUsd(cents: number): string {
  return (cents / 100).toFixed(2);
}

/**
 * Function: parseInteger
 *
 * Entero ≥ `min` en un campo de texto; `null` si está vacío, no es un entero o supera 9 dígitos.
 */
export function parseInteger(text: string, min = 0): number | null {
  const s = text.trim();
  if (!/^\d{1,9}$/.test(s)) return null;
  const n = Number(s);
  return n >= min ? n : null;
}

/**
 * Constant: STATUS_TONE
 *
 * Tono visual de cada estado de suscripción.
 */
export const STATUS_TONE: Record<BillingSubscriptionStatus, 'success' | 'warning' | 'danger' | 'neutral' | 'info'> = {
  ACTIVE: 'success', PAST_DUE: 'danger', PENDING: 'warning', CANCELLED: 'neutral', EXPIRED: 'neutral',
};

/**
 * Function: dateToIso
 *
 * `YYYY-MM-DD` (campo de fecha) → instante UTC a medianoche; con `endOfDay` el del día siguiente (el backend usa `paid_at < to`). Devuelve `undefined` si el texto no es una fecha válida.
 */
export function dateToIso(date: string, endOfDay = false): string | undefined {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date)) return undefined;
  const d = new Date(`${date}T00:00:00.000Z`);
  if (Number.isNaN(d.getTime())) return undefined;
  if (endOfDay) d.setUTCDate(d.getUTCDate() + 1);
  return d.toISOString();
}
