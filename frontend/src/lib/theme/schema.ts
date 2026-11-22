import { z } from 'zod';
import { ALLOWED_FONTS } from './fonts';

/**
 * File: schema.ts
 *
 * Zod schema of the theme tokens (v2 vocabulary) and base ← overrides merge. An institution's tokens are the base of the reference
 * theme plus the overrides the administrator saves (see <getTheme>).
 */

const hex = z.string().regex(/^#[0-9a-fA-F]{6}$/, 'color hex #RRGGBB');
const int = (min: number, max: number) => z.number().int().min(min).max(max);
const group = <K extends string>(keys: readonly K[]) =>
  z.object(Object.fromEntries(keys.map((k) => [k, hex])) as Record<K, typeof hex>).strict();

/**
 * Constant: COLOR_GROUPS
 *
 * Color groups and the keys of each; every value is `#RRGGBB`.
 */
export const COLOR_GROUPS = {
  bg: ['app', 'surface', 'sunken', 'elevated', 'sidebar', 'inverse'],
  fg: ['primary', 'default', 'muted', 'subtle', 'disabled', 'onBrand', 'onStrong', 'link', 'linkHover'],
  border: ['subtle', 'default', 'strong', 'focus'],
  fill: ['subtle', 'subtleHover', 'strong', 'strongHover'],
  accent: ['default', 'hover', 'soft', 'softHover'],
  status: ['success', 'successSoft', 'info', 'infoSoft', 'warning', 'warningSoft', 'danger', 'dangerSoft', 'xp', 'xpSoft'],
} as const;

const font = z.enum(ALLOWED_FONTS);

/**
 * Constant: themeTokensSchema
 *
 * Strict schema (rejects unknown keys) of the complete tokens: colors, fonts (from <ALLOWED_FONTS>, base size 12–20 px),
 * radii (0–32 px), focus ring (`rgba(...)`), layout (sidebar or top bar, density, width 200–320 px) and `colorScheme`.
 */
export const themeTokensSchema = z.object({
  color: z.object({
    bg: group(COLOR_GROUPS.bg),
    fg: group(COLOR_GROUPS.fg),
    border: group(COLOR_GROUPS.border),
    fill: group(COLOR_GROUPS.fill),
    accent: group(COLOR_GROUPS.accent),
    status: group(COLOR_GROUPS.status),
  }).strict(),
  font: z.object({ sans: font, display: font, serif: font, mono: font, baseSizePx: int(12, 20) }).strict(),
  radius: z.object({ sm: int(0, 32), md: int(0, 32), lg: int(0, 32), xl: int(0, 32), '2xl': int(0, 32) }).strict(),
  shadow: z.object({ focusRing: z.string().regex(/^rgba\(\d{1,3},\d{1,3},\d{1,3},(0|0?\.\d{1,3}|1)\)$/) }).strict(),
  layout: z.object({ navStyle: z.enum(['sidebar', 'topbar']), density: z.enum(['comfortable', 'compact']), sidebarWidthPx: int(200, 320) }).strict(),
  colorScheme: z.enum(['light', 'dark']),
}).strict();

/**
 * Type: ThemeTokens
 *
 * Complete and valid tokens of a theme.
 */
export type ThemeTokens = z.infer<typeof themeTokensSchema>;

/**
 * Constant: partialThemeTokensSchema
 *
 * Overrides: nested subset of the schema (each level optional, also strict).
 */
export const partialThemeTokensSchema = z.object({
  color: z.object({
    bg: group(COLOR_GROUPS.bg).partial(),
    fg: group(COLOR_GROUPS.fg).partial(),
    border: group(COLOR_GROUPS.border).partial(),
    fill: group(COLOR_GROUPS.fill).partial(),
    accent: group(COLOR_GROUPS.accent).partial(),
    status: group(COLOR_GROUPS.status).partial(),
  }).strict().partial(),
  font: themeTokensSchema.shape.font.partial(),
  radius: themeTokensSchema.shape.radius.partial(),
  shadow: themeTokensSchema.shape.shadow.partial(),
  layout: themeTokensSchema.shape.layout.partial(),
  colorScheme: themeTokensSchema.shape.colorScheme,
}).strict().partial();

/**
 * Type: ThemeOverrides
 *
 * Nested subset of <ThemeTokens> that is saved per institution.
 */
export type ThemeOverrides = z.infer<typeof partialThemeTokensSchema>;

/**
 * Constant: FORBIDDEN_KEYS
 *
 * Keys that are never copied when merging (protection against prototype pollution).
 */
const FORBIDDEN_KEYS = new Set(['__proto__', 'constructor', 'prototype']);

/**
 * Function: mergeTokens
 *
 * Merge base ← overrides. Nested objects are merged key by key, scalars are replaced
 * and `undefined` keys are ignored. `overrides` is first validated with `partialThemeTokensSchema`
 * (strict: rejects unknown keys, including `__proto__`) and the result is validated again
 * with `themeTokensSchema`; it throws `ZodError` if either validation fails (e.g. `null`).
 * It does not mutate `base`.
 *
 * Parameters:
 *
 *    base      - Complete tokens (reference theme).
 *    overrides - Changes saved by the institution.
 *
 * Returns:
 *
 *    The merged and validated tokens.
 */
export function mergeTokens(base: ThemeTokens, overrides: ThemeOverrides): ThemeTokens {
  const safe = partialThemeTokensSchema.parse(overrides);
  const out: Record<string, unknown> = structuredClone(base);
  const walk = (target: Record<string, unknown>, src: Record<string, unknown>) => {
    for (const [k, v] of Object.entries(src)) {
      if (v === undefined || FORBIDDEN_KEYS.has(k)) continue;
      if (v && typeof v === 'object' && !Array.isArray(v) && typeof target[k] === 'object' && target[k] !== null) {
        walk(target[k] as Record<string, unknown>, v as Record<string, unknown>);
      } else {
        target[k] = v;
      }
    }
  };
  walk(out, safe as Record<string, unknown>);
  return themeTokensSchema.parse(out);
}
