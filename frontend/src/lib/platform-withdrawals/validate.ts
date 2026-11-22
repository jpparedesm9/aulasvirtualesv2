/**
 * File: platform-withdrawals/validate.ts
 *
 * Validación en el navegador del texto libre del motivo de rechazo y de la referencia de pago, con las mismas reglas del servidor.
 */

/**
 * Constants: REASON_MAX, REFERENCE_MAX
 *
 * Motivo y referencia: lo que el backend acepta (`PlatformWithdrawalController.clean`), para avisar antes de enviar.
 */
export const REASON_MAX = 500;
export const REFERENCE_MAX = 120;

/**
 * Constant: FORBIDDEN
 *
 * Controles C0/C1, separadores de línea y párrafo (U+2028/2029) y controles bidireccionales (U+202A–202E, U+2066–2069).
 */
const FORBIDDEN = /[\p{Cc}\u2028\u2029\u202A-\u202E\u2066-\u2069]/u;

/**
 * Type: FreeTextResult
 *
 * Resultado de <checkFreeText>: el valor ya recortado o el motivo del rechazo (`required`, `tooLong` o `invalidChars`).
 */
export type FreeTextResult = { ok: true; value: string } | { ok: false; error: 'required' | 'tooLong' | 'invalidChars' };

/**
 * Function: checkFreeText
 *
 * Recorta y valida con las mismas reglas del servidor (la longitud cuenta unidades UTF-16, como `String.length` en Java).
 */
export function checkFreeText(raw: string, max: number): FreeTextResult {
  const value = raw.trim();
  if (!value) return { ok: false, error: 'required' };
  if (value.length > max) return { ok: false, error: 'tooLong' };
  if (FORBIDDEN.test(value)) return { ok: false, error: 'invalidChars' };
  return { ok: true, value };
}
