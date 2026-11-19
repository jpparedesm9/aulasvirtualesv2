/**
 * Cédula ecuatoriana y RUC de persona natural: el MISMO algoritmo que `EcuadorId` del backend (que vuelve a validar al crear el pedido).
 * Solo forma y dígito verificador. Cédula: 10 dígitos, provincia 01–24 o 30, tercer dígito menor que 6 y módulo 10 con los coeficientes
 * 2,1,2,1,2,1,2,1,2 (un producto mayor que 9 resta 9). RUC de persona natural: la cédula más `001`.
 */
const COEFFICIENTS = [2, 1, 2, 1, 2, 1, 2, 1, 2] as const;

/** Quita espacios y guiones como `EcuadorId.normalize` (el `\s` de Java sin Unicode: espacio, tab, saltos de línea, \v y \f). */
export function normalizeEcuadorId(raw: string): string {
  return raw.replace(/[ \t\n\v\f\r-]/g, '');
}

export function isValidEcuadorId(raw: string): boolean {
  const id = normalizeEcuadorId(raw);
  if (!/^[0-9]+$/.test(id)) return false;
  if (id.length === 10) return validIdentityCard(id);
  if (id.length === 13) return id.endsWith('001') && validIdentityCard(id.slice(0, 10));
  return false;
}

function validIdentityCard(card: string): boolean {
  const province = Number(card.slice(0, 2));
  if ((province < 1 || province > 24) && province !== 30) return false;
  if (Number(card[2]) >= 6) return false;
  let sum = 0;
  COEFFICIENTS.forEach((c, i) => {
    const product = Number(card[i]) * c;
    sum += product > 9 ? product - 9 : product;
  });
  return (10 - (sum % 10)) % 10 === Number(card[9]);
}
