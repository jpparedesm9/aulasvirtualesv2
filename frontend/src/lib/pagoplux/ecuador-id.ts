import type { IdType } from '@/lib/billing-profiles/types';

/**
 * File: pagoplux/ecuador-id.ts
 *
 * Browser-side validation of Ecuadorian cédula and RUC, with the same algorithm as the backend.
 */

/**
 * Type: EcuadorIdKind
 *
 * Ecuadorian cédula and RUC: the SAME algorithm as the backend's `EcuadorId` (which validates again when creating the order and saving a profile).
 * Form and check digit only.
 * - Cédula: 10 digits, province 01–24 or 30, third digit less than 6 and modulo 10 with the coefficients 2,1,2,1,2,1,2,1,2 (a product
 *   greater than 9 subtracts 9).
 * - Natural-person RUC: the cédula plus an establishment other than `000`.
 * - Private-company RUC: third digit 9, modulo 11 with 4,3,2,7,6,5,4,3,2 and the check digit in the tenth digit; establishment ≠ `000`.
 * - Public-entity RUC: third digit 6, modulo 11 with 3,2,7,6,5,4,3,2 and the check digit in the ninth digit; the last four ≠ `0000`.
 */
export type EcuadorIdKind = 'CEDULA' | 'RUC_NATURAL' | 'RUC_COMPANY' | 'RUC_PUBLIC';

const CARD_COEFFICIENTS = [2, 1, 2, 1, 2, 1, 2, 1, 2] as const;
const COMPANY_COEFFICIENTS = [4, 3, 2, 7, 6, 5, 4, 3, 2] as const;
const PUBLIC_COEFFICIENTS = [3, 2, 7, 6, 5, 4, 3, 2] as const;

/**
 * Function: normalizeEcuadorId
 *
 * Strips spaces and hyphens like `EcuadorId.normalize` (Java's non-Unicode `\s`: space, tab, line breaks, \v and \f).
 */
export function normalizeEcuadorId(raw: string): string {
  return raw.replace(/[ \t\n\v\f\r-]/g, '');
}

/**
 * Function: ecuadorIdKind
 *
 * The kind of the identification (normalized first); `null` if it is not a valid identification.
 */
export function ecuadorIdKind(raw: string): EcuadorIdKind | null {
  const id = normalizeEcuadorId(raw);
  if (!/^[0-9]+$/.test(id)) return null;
  if (id.length === 10) return validIdentityCard(id) ? 'CEDULA' : null;
  if (id.length === 13) return rucKind(id);
  return null;
}

/**
 * Function: isValidEcuadorId
 *
 * True if <ecuadorIdKind> recognizes the identification as a valid cédula or RUC.
 */
export function isValidEcuadorId(raw: string): boolean {
  return ecuadorIdKind(raw) !== null;
}

/**
 * Function: matchesIdType
 *
 * Whether the identification is valid and of the chosen type: `CEDULA` requires a cédula; `RUC`, any of the three RUCs.
 */
export function matchesIdType(type: IdType, raw: string): boolean {
  const kind = ecuadorIdKind(raw);
  if (kind === null) return false;
  return type === 'CEDULA' ? kind === 'CEDULA' : type === 'RUC' && kind !== 'CEDULA';
}

function rucKind(id: string): EcuadorIdKind | null {
  if (!validProvince(id)) return null;
  switch (id[2]) {
    case '9': return !id.endsWith('000') && modulo11(id, COMPANY_COEFFICIENTS) === Number(id[9]) ? 'RUC_COMPANY' : null;
    case '6': return !id.endsWith('0000') && modulo11(id, PUBLIC_COEFFICIENTS) === Number(id[8]) ? 'RUC_PUBLIC' : null;
    default: return !id.endsWith('000') && validIdentityCard(id.slice(0, 10)) ? 'RUC_NATURAL' : null;
  }
}

/**
 * Function: modulo11
 *
 * The modulo-11 check digit of the leading digits; 10 (which does not fit in one digit) matches none.
 */
function modulo11(id: string, coefficients: readonly number[]): number {
  const sum = coefficients.reduce((acc, c, i) => acc + Number(id[i]) * c, 0);
  const rest = sum % 11;
  return rest === 0 ? 0 : 11 - rest;
}

function validProvince(id: string): boolean {
  const province = Number(id.slice(0, 2));
  return (province >= 1 && province <= 24) || province === 30;
}

function validIdentityCard(card: string): boolean {
  if (!validProvince(card)) return false;
  if (Number(card[2]) >= 6) return false;
  let sum = 0;
  CARD_COEFFICIENTS.forEach((c, i) => {
    const product = Number(card[i]) * c;
    sum += product > 9 ? product - 9 : product;
  });
  return (10 - (sum % 10)) % 10 === Number(card[9]);
}
