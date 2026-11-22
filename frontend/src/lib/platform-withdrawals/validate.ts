/**
 * File: platform-withdrawals/validate.ts
 *
 * Browser-side validation of the free text of the rejection reason and the payment reference, with the same rules as the server.
 */

/**
 * Constants: REASON_MAX, REFERENCE_MAX
 *
 * Reason and reference: what the backend accepts (`PlatformWithdrawalController.clean`), to warn before sending.
 */
export const REASON_MAX = 500;
export const REFERENCE_MAX = 120;

/**
 * Constant: FORBIDDEN
 *
 * C0/C1 controls, line and paragraph separators (U+2028/2029) and bidirectional controls (U+202A–202E, U+2066–2069).
 */
const FORBIDDEN = /[\p{Cc}\u2028\u2029\u202A-\u202E\u2066-\u2069]/u;

/**
 * Type: FreeTextResult
 *
 * Result of <checkFreeText>: the already trimmed value or the reason for rejection (`required`, `tooLong` or `invalidChars`).
 */
export type FreeTextResult = { ok: true; value: string } | { ok: false; error: 'required' | 'tooLong' | 'invalidChars' };

/**
 * Function: checkFreeText
 *
 * Trims and validates with the same rules as the server (length counts UTF-16 units, like `String.length` in Java).
 */
export function checkFreeText(raw: string, max: number): FreeTextResult {
  const value = raw.trim();
  if (!value) return { ok: false, error: 'required' };
  if (value.length > max) return { ok: false, error: 'tooLong' };
  if (FORBIDDEN.test(value)) return { ok: false, error: 'invalidChars' };
  return { ok: true, value };
}
