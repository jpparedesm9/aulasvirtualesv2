/**
 * File: membership/money.ts
 *
 * Lectura y escritura del precio de la membresía en el campo de la oferta.
 */
const USD = /^(\d{1,4})(?:[.,](\d{1,2}))?$/;
/**
 * Constant: MAX_PRICE_CENTS
 *
 * Tope de la membresía: 100000 centavos (spec B §3).
 */
export const MAX_PRICE_CENTS = 100_000;

/**
 * Function: parseUsdToCents
 *
 * «15», «15.5» o «15,50» → centavos; `null` si no es un importe válido entre 0 y 1000 USD. Sin coma flotante.
 */
export function parseUsdToCents(input: string): number | null {
  const m = USD.exec(input.trim());
  if (!m) return null;
  const cents = Number(m[1]) * 100 + Number((m[2] ?? '0').padEnd(2, '0'));
  return cents <= MAX_PRICE_CENTS ? cents : null;
}

/**
 * Function: centsToInput
 *
 * Centavos → texto del campo de precio («15.00»).
 */
export function centsToInput(cents: number): string {
  return `${Math.trunc(cents / 100)}.${String(cents % 100).padStart(2, '0')}`;
}
