import type { ThemeOverrides, ThemeTokens } from './schema';

type Plain = Record<string, unknown>;

/**
 * File: editor.ts
 *
 * Theme editor utilities: base→current difference (what is saved as overrides) and path access to the tokens.
 */

const FORBIDDEN_KEYS = new Set(['__proto__', 'constructor', 'prototype']);

const isPlain = (v: unknown): v is Plain => typeof v === 'object' && v !== null && !Array.isArray(v);

/**
 * Function: diffOverrides
 *
 * Deep base→current difference: only differing leaves (what is saved as overrides).
 *
 * Parameters:
 *
 *    base    - Tokens of the reference theme.
 *    current - Edited tokens.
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
 * Copy with the value at path `a.b.c`. Rejects nonexistent paths or ones that point to `__proto__`.
 * It validates neither the value nor the final leaf: the path only has to cross existing objects.
 *
 * Throws:
 *
 *    Error if the path has an empty or forbidden segment (`__proto__`, `constructor`, `prototype`) or if an intermediate step is not an object.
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
 * Reads the value at path `a.b.c`; `undefined` if it does not exist.
 */
export function getTokenAt(tokens: ThemeTokens, path: string): unknown {
  return path.split('.').reduce<unknown>((acc, k) => (isPlain(acc) && Object.hasOwn(acc, k) ? acc[k] : undefined), tokens);
}
