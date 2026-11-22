/**
 * File: billing/money.ts
 *
 * Conversión entre centavos y dólares para mostrar y leer importes.
 */

/**
 * Function: formatUsd
 *
 * Centavos → moneda USD en el idioma de la persona (siempre dos decimales).
 */
export function formatUsd(cents: number, locale: string): string {
  return new Intl.NumberFormat(locale, { style: 'currency', currency: 'USD', minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(cents / 100);
}

/**
 * Function: monthlyEquivalent
 *
 * Lo que cuesta al mes un plan anual (para mostrar «equivale a X/mes»).
 */
export function monthlyEquivalent(annualCents: number): number {
  return Math.round(annualCents / 12);
}

/**
 * Function: parseUsdToCents
 *
 * Importe en dólares escrito por una persona (con signo opcional, punto o coma, hasta dos decimales) → centavos enteros, sin pasar por
 * coma flotante. `null` si no es un importe válido (hasta 9 dígitos enteros).
 */
export function parseUsdToCents(input: string): number | null {
  const m = /^([+-])?(\d{1,9})(?:[.,](\d{1,2}))?$/.exec(input.trim());
  if (!m) return null;
  const cents = Number(m[2]) * 100 + Number((m[3] ?? '').padEnd(2, '0'));
  return m[1] === '-' ? -cents : cents;
}
