import type { ThemeOverrides, ThemeTokens } from './schema';

type Plain = Record<string, unknown>;

/**
 * File: editor.ts
 *
 * Utilidades del editor de tema: diferencia base→actual (lo que se guarda como overrides) y acceso por ruta a los tokens.
 */

const FORBIDDEN_KEYS = new Set(['__proto__', 'constructor', 'prototype']);

const isPlain = (v: unknown): v is Plain => typeof v === 'object' && v !== null && !Array.isArray(v);

/**
 * Function: diffOverrides
 *
 * Diferencia profunda base→current: solo hojas distintas (lo que se guarda como overrides).
 *
 * Parameters:
 *
 *    base    - Tokens del tema de referencia.
 *    current - Tokens editados.
 */
export function diffOverrides(base: ThemeTokens, current: ThemeTokens): ThemeOverrides {
  const walk = (b: Plain, c: Plain): Plain | undefined => {
    const out: Plain = {};
    for (const [k, v] of Object.entries(c)) {
      const bv = b[k];
      if (isPlain(v)) {
        const inner = walk(isPlain(bv) ? bv : {}, v);
        if (inner) out[k] = inner;
      } else if (v !== bv) out[k] = v;
    }
    return Object.keys(out).length ? out : undefined;
  };
  return (walk(base as unknown as Plain, current as unknown as Plain) ?? {}) as ThemeOverrides;
}

/**
 * Function: setTokenAt
 *
 * Copia con el valor en la ruta `a.b.c`. Rechaza rutas inexistentes o que apunten a `__proto__`.
 * No valida el valor ni la hoja final: la ruta solo debe cruzar objetos existentes.
 *
 * Throws:
 *
 *    Error si la ruta tiene un segmento vacío o prohibido (`__proto__`, `constructor`, `prototype`) o si un tramo intermedio no es un objeto.
 */
export function setTokenAt(tokens: ThemeTokens, path: string, value: unknown): ThemeTokens {
  const copy = structuredClone(tokens) as unknown as Plain;
  const keys = path.split('.');
  if (keys.some((k) => !k || FORBIDDEN_KEYS.has(k))) throw new Error(`invalid token path: ${path}`);
  let cursor: Plain = copy;
  for (const k of keys.slice(0, -1)) {
    const next = cursor[k];
    if (!isPlain(next)) throw new Error(`unknown token path: ${path}`);
    cursor = next;
  }
  cursor[keys[keys.length - 1]!] = value;
  return copy as unknown as ThemeTokens;
}

/**
 * Function: getTokenAt
 *
 * Lee el valor en la ruta `a.b.c`; `undefined` si no existe.
 */
export function getTokenAt(tokens: ThemeTokens, path: string): unknown {
  return path.split('.').reduce<unknown>((acc, k) => (isPlain(acc) && Object.hasOwn(acc, k) ? acc[k] : undefined), tokens);
}
