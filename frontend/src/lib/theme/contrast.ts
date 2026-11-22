import type { ThemeTokens } from './schema';

/**
 * File: contrast.ts
 *
 * WCAG contrast check of the theme tokens (spec §5.1), used by the theme editor.
 */

const HEX = /^#[0-9a-fA-F]{6}$/;

const channels = (hex: string): [number, number, number] => [
  parseInt(hex.slice(1, 3), 16),
  parseInt(hex.slice(3, 5), 16),
  parseInt(hex.slice(5, 7), 16),
];

const linear = (c: number): number => {
  const s = c / 255;
  return s <= 0.04045 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4;
};

const luminance = (hex: string): number => {
  const [r, g, b] = channels(hex);
  return 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b);
};

/**
 * Function: rawRatio
 *
 * Unrounded WCAG contrast ratio: WCAG does not round, so the threshold is decided with it (rounding is only for display).
 */
function rawRatio(a: string, b: string): number {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

/**
 * Function: contrastRatio
 *
 * WCAG contrast ratio between two `#RRGGBB` colors, rounded to 2 decimals (to display and to compare with what is stored).
 */
export function contrastRatio(a: string, b: string): number {
  return Math.round(rawRatio(a, b) * 100) / 100;
}

/**
 * Function: meetsMinimum
 *
 * Does it meet the minimum? It is decided with the unrounded ratio.
 */
export const meetsMinimum = (a: string, b: string, min: number): boolean => rawRatio(a, b) >= min;

/**
 * Function: mixSrgb
 *
 * Linear per-channel mix in sRGB, like `color-mix(in srgb, a weightA%, b)`.
 *
 * Parameters:
 *
 *    a       - First `#RRGGBB` color.
 *    b       - Second color.
 *    weightA - Percentage (0–100) of the first.
 */
export function mixSrgb(a: string, b: string, weightA: number): string {
  const w = weightA / 100;
  const ca = channels(a);
  const cb = channels(b);
  return `#${ca
    .map((v, i) => Math.round(v * w + cb[i]! * (1 - w)).toString(16).padStart(2, '0'))
    .join('')}`;
}

/**
 * Interface: ContrastViolation
 *
 * Pair below its minimum: text path (`path`), background path (`against`), ratio obtained and required minimum.
 */
export interface ContrastViolation {
  path: string;
  against: string;
  ratio: number;
  min: number;
}

export const violationKey = (v: ContrastViolation): string => `${v.path}|${v.against}`;

/**
 * Interface: ContrastPair
 *
 * Text/background pair to evaluate. With `mixWithPrimary` the state color is measured mixed at 55 % with `color.fg.primary`.
 */
export interface ContrastPair {
  path: string;
  against: string;
  min: number;
  /** State text: measured mixed at 55 % with `color.fg.primary`. */
  mixWithPrimary?: boolean;
}

const BG_TEXTO = ['app', 'surface', 'sunken', 'elevated', 'sidebar'];
const BG_BASE = ['app', 'surface'];
const STATUS = ['success', 'info', 'warning', 'danger', 'xp'];

const pares = (paths: string[], against: string[], min: number): ContrastPair[] =>
  paths.flatMap((path) => against.map((a) => ({ path, against: a, min })));

/**
 * Constant: CONTRAST_PAIRS
 *
 * Pairs evaluated by <checkContrast> (spec §5.1): foreground text over its backgrounds (4.5), links, text over brand and over
 * strong fill (4.5), states over the surface and its soft variant (4.5, mixed with the primary), and `fg.subtle`, focus border
 * and accent over the base backgrounds (3).
 */
export const CONTRAST_PAIRS: readonly ContrastPair[] = [
  ...pares(['color.fg.primary', 'color.fg.default', 'color.fg.muted'], BG_TEXTO.map((k) => `color.bg.${k}`), 4.5),
  ...pares(['color.fg.link', 'color.fg.linkHover'], BG_BASE.map((k) => `color.bg.${k}`), 4.5),
  ...pares(['color.fg.onBrand'], ['color.accent.default', 'color.accent.hover'], 4.5),
  ...pares(['color.fg.onStrong'], ['color.fill.strong', 'color.fill.strongHover'], 4.5),
  ...STATUS.flatMap((s) =>
    ['color.bg.surface', `color.status.${s}Soft`].map((against) => ({
      path: `color.status.${s}`,
      against,
      min: 4.5,
      mixWithPrimary: true,
    })),
  ),
  ...pares(['color.fg.subtle'], BG_BASE.map((k) => `color.bg.${k}`), 3),
  ...pares(['color.border.focus', 'color.accent.default'], BG_BASE.map((k) => `color.bg.${k}`), 3),
];

const leer = (tokens: ThemeTokens, path: string): string | undefined => {
  let cur: unknown = tokens;
  for (const parte of path.split('.')) {
    if (cur === null || typeof cur !== 'object') return undefined;
    cur = (cur as Record<string, unknown>)[parte];
  }
  return typeof cur === 'string' && HEX.test(cur) ? cur : undefined;
};

/**
 * Function: checkContrast
 *
 * Pairs below their minimum (at most one per pair), sorted by `path` and then `against`. Pairs with any color absent or that is not
 * `#RRGGBB` are skipped.
 *
 * Parameters:
 *
 *    tokens - Tokens to evaluate.
 *
 * Returns:
 *
 *    List of <ContrastViolation>; empty if everything complies.
 */
export function checkContrast(tokens: ThemeTokens): ContrastViolation[] {
  const primary = leer(tokens, 'color.fg.primary');
  const out: ContrastViolation[] = [];
  for (const par of CONTRAST_PAIRS) {
    const base = leer(tokens, par.path);
    const fondo = leer(tokens, par.against);
    if (!base || !fondo) continue;
    let color = base;
    if (par.mixWithPrimary) {
      if (!primary) continue;
      color = mixSrgb(base, primary, 55);
    }
    if (!meetsMinimum(color, fondo, par.min)) out.push({ path: par.path, against: par.against, ratio: contrastRatio(color, fondo), min: par.min });
  }
  return out.sort((x, y) => x.path.localeCompare(y.path) || x.against.localeCompare(y.against));
}
