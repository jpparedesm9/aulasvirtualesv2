import type { IdType } from '@/lib/billing-profiles/types';

/**
 * File: pagoplux/ecuador-id.ts
 *
 * Validación en el navegador de cédula y RUC ecuatorianos, con el mismo algoritmo que el backend.
 */

/**
 * Type: EcuadorIdKind
 *
 * Cédula y RUC ecuatorianos: el MISMO algoritmo que `EcuadorId` del backend (que vuelve a validar al crear el pedido y al guardar un perfil).
 * Solo forma y dígito verificador.
 * - Cédula: 10 dígitos, provincia 01–24 o 30, tercer dígito menor que 6 y módulo 10 con los coeficientes 2,1,2,1,2,1,2,1,2 (un producto
 *   mayor que 9 resta 9).
 * - RUC de persona natural: la cédula más un establecimiento distinto de `000`.
 * - RUC de sociedad privada: tercer dígito 9, módulo 11 con 4,3,2,7,6,5,4,3,2 y el verificador en el décimo dígito; establecimiento ≠ `000`.
 * - RUC de entidad pública: tercer dígito 6, módulo 11 con 3,2,7,6,5,4,3,2 y el verificador en el noveno dígito; los cuatro últimos ≠ `0000`.
 */
export type EcuadorIdKind = 'CEDULA' | 'RUC_NATURAL' | 'RUC_COMPANY' | 'RUC_PUBLIC';

const CARD_COEFFICIENTS = [2, 1, 2, 1, 2, 1, 2, 1, 2] as const;
const COMPANY_COEFFICIENTS = [4, 3, 2, 7, 6, 5, 4, 3, 2] as const;
const PUBLIC_COEFFICIENTS = [3, 2, 7, 6, 5, 4, 3, 2] as const;

/**
 * Function: normalizeEcuadorId
 *
 * Quita espacios y guiones como `EcuadorId.normalize` (el `\s` de Java sin Unicode: espacio, tab, saltos de línea, \v y \f).
 */
export function normalizeEcuadorId(raw: string): string {
  return raw.replace(/[ \t\n\v\f\r-]/g, '');
}

/**
 * Function: ecuadorIdKind
 *
 * El tipo de la identificación (normalizada primero); `null` si no es una identificación válida.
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
 * Verdadero si <ecuadorIdKind> reconoce la identificación como cédula o RUC válidos.
 */
export function isValidEcuadorId(raw: string): boolean {
  return ecuadorIdKind(raw) !== null;
}

/**
 * Function: matchesIdType
 *
 * Si la identificación es válida y del tipo elegido: `CEDULA` exige una cédula; `RUC`, cualquiera de los tres RUC.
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
 * El verificador de módulo 11 de los primeros dígitos; 10 (que no cabe en un dígito) no coincide con ninguno.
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
